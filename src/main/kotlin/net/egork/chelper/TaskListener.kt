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
        // the port is free once the thread that was waiting on it has let go
        val serving = thread
        thread = null
        if (serving != null && serving !== Thread.currentThread()) {
            try {
                serving.join(2000)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    override fun dispose() = stop()

    private fun serve(socket: ServerSocket) {
        while (!socket.isClosed) {
            val body = try {
                socket.accept().use { connection -> read(connection) }
            } catch (e: Throwable) {
                // closed, or a client that did not speak HTTP in time
                null
            }
            if (body != null && !project.isDisposed) {
                try {
                    receiver?.receive(body)
                } catch (e: Throwable) {
                    Messenger.publishMessage("Could not take the task sent by the browser: ${e.message}",
                        NotificationType.ERROR)
                }
            }
        }
    }

    /**
     * Reads one request and answers it. A client that sends a Content-Length gets its answer as soon as
     * the body is in; one that does not is read until it closes its side.
     */
    private fun read(connection: Socket): String? {
        connection.soTimeout = READ_TIMEOUT
        val input = connection.getInputStream()
        val head = ByteArrayOutputStream()
        // headers end with an empty line
        while (!endsWithEmptyLine(head)) {
            val c = input.read()
            if (c == -1 || head.size() > MAX_HEAD) {
                return null
            }
            head.write(c)
        }
        var length = -1
        for (line in head.toString(StandardCharsets.ISO_8859_1).lines()) {
            val at = line.indexOf(':')
            if (at != -1 && line.substring(0, at).trim().equals("Content-Length", true)) {
                length = line.substring(at + 1).trim().toIntOrNull() ?: -1
            }
        }
        if (length > MAX_BODY) {
            respond(connection, "413 Payload Too Large")
            return null
        }
        val body = if (length >= 0) input.readNBytes(length) else readLimited(input)
        if (body == null) {
            respond(connection, "413 Payload Too Large")
            return null
        }
        respond(connection, "200 OK")
        return String(body, StandardCharsets.UTF_8)
    }

    private fun endsWithEmptyLine(head: ByteArrayOutputStream): Boolean {
        val bytes = head.toByteArray()
        val n = bytes.size
        return n >= 4 && bytes[n - 4] == '\r'.code.toByte() && bytes[n - 3] == '\n'.code.toByte() &&
            bytes[n - 2] == '\r'.code.toByte() && bytes[n - 1] == '\n'.code.toByte() ||
            n >= 2 && bytes[n - 2] == '\n'.code.toByte() && bytes[n - 1] == '\n'.code.toByte()
    }

    private fun readLimited(input: InputStream): ByteArray? {
        val body = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) {
                return body.toByteArray()
            }
            body.write(buffer, 0, read)
            if (body.size() > MAX_BODY) {
                return null
            }
        }
    }

    private fun respond(connection: Socket, status: String) {
        try {
            val output = connection.getOutputStream()
            output.write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
            output.flush()
        } catch (ignored: Exception) {
        }
    }

    companion object {
        /** The port Competitive Companion sends to for CHelper; a system property overrides it for tests. */
        val PORT: Int = Integer.getInteger("chelper.port", 4243)
        private const val READ_TIMEOUT = 5000
        private const val MAX_HEAD = 64 * 1024
        private const val MAX_BODY = 8 * 1024 * 1024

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
