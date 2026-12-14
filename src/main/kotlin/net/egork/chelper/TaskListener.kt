package net.egork.chelper

import com.intellij.execution.runners.ExecutionUtil
import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
import net.egork.chelper.util.Messenger
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import javax.swing.Icon

/**
 * Listens on a local port for tasks sent by the browser. Competitive Companion
 * (https://github.com/jmerle/competitive-companion) posts them to this port out of the box.
 *
 * One project at a time can have the port. The listener is switched on when a CHelper project opens,
 * if the port is free, and can be switched off and on from the toolbar.
 */
@Service(Service.Level.PROJECT)
class TaskListener(private val project: Project) : Disposable {
    /** What to do with the body of a request; called on the listener's own thread. */
    fun interface Receiver {
        fun receive(body: String)
    }

    @Volatile
    private var receiver: Receiver? = null

    @Volatile
    private var server: ServerSocket? = null
    private var thread: Thread? = null

    /** The connection being read, so that switching off can cut it short. */
    @Volatile
    private var active: Socket? = null

    /** Whether the project takes tasks from the browser at all, i.e. is a CHelper project. */
    val isAvailable: Boolean
        get() = receiver != null

    val isListening: Boolean
        get() = server?.isClosed == false

    /** Sets what receives the tasks and switches the listener on, quietly staying off if the port is taken. */
    fun install(receiver: Receiver) {
        this.receiver = receiver
        start()
    }

    /** @return whether the listener is on now */
    @Synchronized
    fun start(): Boolean {
        if (isListening) {
            return true
        }
        val socket = try {
            ServerSocket(PORT, 50, InetAddress.getLoopbackAddress())
        } catch (e: Exception) {
            return false
        }
        server = socket
        val serving = Thread({ serve(socket) }, "CHelper task listener")
        serving.isDaemon = true
        serving.start()
        thread = serving
        return true
    }

    @Synchronized
    fun stop() {
        try {
            server?.close()
        } catch (ignored: Exception) {
        }
        server = null
        try {
            active?.close()
        } catch (ignored: Exception) {
        }
        // The port is free once the thread that was waiting on it has let go. With its sockets closed
        // that takes a moment; it is not waited for longer than that, this may be the UI thread.
        val serving = thread
        thread = null
        if (serving != null && serving !== Thread.currentThread()) {
            try {
                serving.join(STOP_WAIT)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    override fun dispose() = stop()

    private fun serve(socket: ServerSocket) {
        while (!socket.isClosed) {
            val body = try {
                socket.accept().use { connection ->
                    active = connection
                    try {
                        read(connection)
                    } finally {
                        active = null
                    }
                }
            } catch (e: Throwable) {
                // closed, or a client that did not speak HTTP in time
                null
            }
            // switched off while the request was coming in: it is not taken
            if (body != null && server === socket && !project.isDisposed) {
                try {
                    receiver?.receive(body)
                } catch (e: Throwable) {
                    Messenger.publishMessage("Could not take the task sent by the browser: " +
                        Messenger.escape(e.message), NotificationType.ERROR)
                }
            }
        }
    }

    /**
     * Reads one request and answers it; null if it is not one to take.
     *
     * The port is open to every program on this machine and, through the browser, to every web page. A
     * page is told apart by the Origin its requests carry: the extension sends the origin of an extension
     * or none, and nothing else is taken: not the origin of a page, and not the "null" a page in a
     * sandboxed frame or one opened from a file sends. A task is posted: no other method is taken.
     * Requests have to be addressed to this machine by its loopback name, are limited in size and have to
     * arrive within [REQUEST_TIMEOUT].
     */
    private fun read(connection: Socket): String? {
        val deadline = System.currentTimeMillis() + REQUEST_TIMEOUT
        connection.soTimeout = READ_TIMEOUT
        val input = connection.getInputStream()
        val head = ByteArrayOutputStream()
        var tail = 0
        // headers end with an empty line
        while (tail and 0xFFFF != 0x0A0A && tail != 0x0D0A0D0A) {
            val c = input.read()
            if (c == -1 || head.size() > MAX_HEAD || System.currentTimeMillis() > deadline) {
                return null
            }
            head.write(c)
            tail = (tail shl 8) or c
        }
        var length = -1
        var badLength = false
        val lines = head.toString(StandardCharsets.ISO_8859_1).lines()
        if (lines.first().trimEnd('\r').substringBefore(' ') != "POST") {
            respond(connection, "405 Method Not Allowed")
            return null
        }
        for (line in lines.drop(1)) {
            val at = line.indexOf(':')
            if (at == -1) {
                continue
            }
            val name = line.substring(0, at).trim()
            val value = line.substring(at + 1).trim()
            when {
                name.equals("Content-Length", true) -> {
                    length = value.toIntOrNull() ?: -1
                    badLength = length < 0
                }
                name.equals("Origin", true) -> if (EXTENSION_ORIGINS.none { value.startsWith(it) }) {
                    respond(connection, "403 Forbidden")
                    return null
                }
                name.equals("Host", true) -> if (!isLoopback(value)) {
                    respond(connection, "403 Forbidden")
                    return null
                }
            }
        }
        if (badLength) {
            respond(connection, "400 Bad Request")
            return null
        }
        if (length > MAX_BODY) {
            respond(connection, "413 Payload Too Large")
            return null
        }
        val body = readBody(input, length, deadline)
        if (body == null) {
            respond(connection, if (length >= 0) "400 Bad Request" else "413 Payload Too Large")
            return null
        }
        respond(connection, "200 OK")
        return String(body, StandardCharsets.UTF_8)
    }

    private fun isLoopback(host: String): Boolean {
        val name = if (host.startsWith("[")) host.substringBefore(']') + "]" else host.substringBefore(':')
        return name.equals("localhost", true) || name == "127.0.0.1" || name == "[::1]"
    }

    /**
     * The body: exactly `length` bytes when the client said how many, otherwise everything until it
     * closes its side. Null if it is cut short, too big or too slow.
     */
    private fun readBody(input: InputStream, length: Int, deadline: Long): ByteArray? {
        val body = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (length < 0 || body.size() < length) {
            if (System.currentTimeMillis() > deadline) {
                return null
            }
            val wanted = if (length < 0) buffer.size else minOf(buffer.size, length - body.size())
            val read = input.read(buffer, 0, wanted)
            if (read == -1) {
                return if (length < 0) body.toByteArray() else null
            }
            body.write(buffer, 0, read)
            if (body.size() > MAX_BODY) {
                return null
            }
        }
        return body.toByteArray()
    }

    private fun respond(connection: Socket, status: String) {
        try {
            val output = connection.getOutputStream()
            output.write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
            output.flush()
            if (!status.startsWith("200")) {
                // What was refused may not have been read to its end, and a connection closed with something
                // unread is reset on some systems: the sender then never sees why. A little of it is read.
                connection.shutdownOutput()
                connection.soTimeout = DRAIN_TIMEOUT
                val input = connection.getInputStream()
                val scratch = ByteArray(8192)
                var left = DRAINED
                while (left > 0) {
                    val read = input.read(scratch)
                    if (read < 0) {
                        break
                    }
                    left -= read
                }
            }
        } catch (ignored: Exception) {
        }
    }

    companion object {
        /** The port Competitive Companion sends to for CHelper; a system property overrides it for tests. */
        val PORT: Int = Integer.getInteger("chelper.port", 4243)
        private const val READ_TIMEOUT = 5000

        /** How long, ms, and how much of a refused request is read before its connection is closed. */
        private const val DRAIN_TIMEOUT = 200
        private const val DRAINED = 65536

        /** A whole request has to arrive within this time, ms. */
        private const val REQUEST_TIMEOUT = 15000

        /** How long switching off waits for the listening thread to let go of the port, ms. */
        private const val STOP_WAIT = 500L
        private const val MAX_HEAD = 64 * 1024
        private const val MAX_BODY = 8 * 1024 * 1024

        /** What the Origin of a request starts with when a browser extension sent it. */
        private val EXTENSION_ORIGINS = listOf("chrome-extension://", "moz-extension://", "safari-web-extension://")

        @JvmStatic
        fun of(project: Project): TaskListener = project.getService(TaskListener::class.java)
    }
}

/**
 * The toolbar switch of the task listener. It shows the state: a globe with a green dot while tasks from
 * the browser are taken, a grey one while they are not.
 */
class ToggleListenerAction : ToggleAction(), DumbAware {
    override fun isSelected(e: AnActionEvent): Boolean = e.project?.let { TaskListener.of(it).isListening } ?: false

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        val listener = TaskListener.of(e.project ?: return)
        if (!state) {
            listener.stop()
        } else if (!listener.start()) {
            Messenger.publishMessage("Port ${TaskListener.PORT} is taken, probably by another CHelper project. " +
                "Switch the listener off there first.", NotificationType.WARNING)
        }
    }

    override fun update(e: AnActionEvent) {
        super.update(e)
        val listener = e.project?.takeIf { !it.isDisposed }?.let { TaskListener.of(it) }
        if (listener != null && !listener.isAvailable) {
            // a project that was open when the plugin was installed has not been looked at yet
            CHelperStartup.ensure(e.project!!)
        }
        val presentation = e.presentation
        presentation.isEnabledAndVisible = listener?.isAvailable == true
        if (listener?.isListening == true) {
            presentation.icon = ON
            presentation.text = "Tasks from Browser: On"
            presentation.description = "Taking tasks sent by Competitive Companion on port ${TaskListener.PORT}. Click to stop."
        } else {
            presentation.icon = OFF
            presentation.text = "Tasks from Browser: Off"
            presentation.description = "Not taking tasks from the browser. Click to listen on port ${TaskListener.PORT}."
        }
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    companion object {
        private val ON: Icon = ExecutionUtil.getLiveIndicator(AllIcons.General.Web)
        private val OFF: Icon = IconLoader.getDisabledIcon(AllIcons.General.Web)
    }
}
