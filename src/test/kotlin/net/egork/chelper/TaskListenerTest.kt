package net.egork.chelper

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The listener that takes tasks from the browser, and its switch on the toolbar.
 */
class TaskListenerTest : BasePlatformTestCase() {
    private val received = LinkedBlockingQueue<String>()

    private fun post(body: String): Int {
        val connection = URI("http://127.0.0.1:${TaskListener.PORT}/").toURL().openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.connectTimeout = 3000
        connection.readTimeout = 10000
        connection.outputStream.use { it.write(body.toByteArray()) }
        return connection.responseCode
    }

    private fun event(action: ToggleListenerAction) =
        TestActionEvent.createTestEvent(action) { id -> if (CommonDataKeys.PROJECT.`is`(id)) project else null }

    fun testListenerAndItsSwitch() {
        val listener = TaskListener.of(project)
        listener.stop()
        val action = ToggleListenerAction()

        // a project that is not a CHelper project has no switch
        val bare = TaskListener(project)
        assertFalse(bare.isAvailable)
        assertFalse(bare.isListening)

        listener.install { received.add(it) }
        assertTrue("on by default when the port is free", listener.isListening)
        val on = event(action)
        action.update(on)
        assertTrue(on.presentation.isVisible)
        assertTrue(action.isSelected(on))
        assertEquals("Tasks from Browser: On", on.presentation.text)
        val iconWhenOn = on.presentation.icon

        // the way Competitive Companion sends a task: answered at once, body handed on as it is
        val payload = "json\n{\"name\": \"A. Probe\", \"tests\": [{\"input\": \"1\\n\", \"output\": \"\u00e4\\n\"}]}"
        assertEquals(200, post(payload))
        assertEquals(payload, received.poll(10, TimeUnit.SECONDS))

        // a client that sends no length and just closes its side
        Socket(InetAddress.getLoopbackAddress(), TaskListener.PORT).use { socket ->
            socket.getOutputStream().write("POST / HTTP/1.0\r\nHost: 127.0.0.1:${TaskListener.PORT}\r\n\r\njson\n{}".toByteArray())
            socket.shutdownOutput()
            assertTrue(String(socket.getInputStream().readAllBytes()).startsWith("HTTP/1.1 200"))
        }
        assertEquals("json\n{}", received.poll(10, TimeUnit.SECONDS))

        // What a web page can send is refused: its requests carry the page's origin. So is a request
        // addressed to another name, one that is too big, and one that ends before it said it would.
        fun raw(request: String): String = Socket(InetAddress.getLoopbackAddress(), TaskListener.PORT).use { socket ->
            socket.getOutputStream().write(request.toByteArray())
            socket.shutdownOutput()
            String(socket.getInputStream().readAllBytes()).lineSequence().firstOrNull() ?: ""
        }
        val host = "Host: 127.0.0.1:${TaskListener.PORT}\r\n"
        assertEquals("HTTP/1.1 403 Forbidden", raw("POST / HTTP/1.1\r\n${host}Origin: https://evil.example\r\nContent-Length: 2\r\n\r\n{}"))
        assertEquals("HTTP/1.1 403 Forbidden", raw("POST / HTTP/1.1\r\nHost: evil.example\r\nContent-Length: 2\r\n\r\n{}"))
        assertEquals("HTTP/1.1 413 Payload Too Large", raw("POST / HTTP/1.1\r\n${host}Content-Length: 999999999\r\n\r\n{}"))
        assertEquals("HTTP/1.1 400 Bad Request", raw("POST / HTTP/1.1\r\n${host}Content-Length: 50\r\n\r\n{}"))
        assertEquals("HTTP/1.1 400 Bad Request", raw("POST / HTTP/1.1\r\n${host}Content-Length: many\r\n\r\n{}"))
        // Only the origin of an extension is taken, or none. A page in a sandboxed frame, and one that is
        // a file or a data: address, sends "null" for its origin: that is a page too.
        for (origin in listOf("null", "http://localhost:${TaskListener.PORT}", "https://chrome-extension://x.example", "file://",
            "CHROME-EXTENSION://abcdef", "")) {
            assertEquals("Origin: $origin", "HTTP/1.1 403 Forbidden",
                raw("POST / HTTP/1.1\r\n${host}Origin: $origin\r\nContent-Length: 2\r\n\r\n{}"))
        }
        // one origin that is fine does not make up for one that is not
        assertEquals("HTTP/1.1 403 Forbidden", raw("POST / HTTP/1.1\r\n${host}Origin: chrome-extension://abcdef\r\n" +
            "Origin: null\r\nContent-Length: 2\r\n\r\n{}"))
        // a task is posted: nothing else is a task
        for (method in listOf("GET", "PUT", "OPTIONS", "post")) {
            assertEquals(method, "HTTP/1.1 405 Method Not Allowed", raw("$method / HTTP/1.1\r\n${host}Content-Length: 2\r\n\r\n{}"))
        }
        assertNull("nothing refused was handed on", received.poll(300, TimeUnit.MILLISECONDS))
        // the extension's own origin is fine, in every browser it runs in
        for (origin in listOf("chrome-extension://abcdef", "moz-extension://0a1b-2c3d", "safari-web-extension://ABCD-12")) {
            assertEquals(origin, "HTTP/1.1 200 OK", raw("POST / HTTP/1.1\r\n${host}Origin: $origin\r\nContent-Length: ${origin.length}\r\n\r\n$origin"))
            assertEquals(origin, received.poll(10, TimeUnit.SECONDS))
        }
        // and so is no origin at all: that is how the extension's request arrives from some browsers, and from a program
        assertEquals("HTTP/1.1 200 OK", raw("POST / HTTP/1.1\r\n${host}Content-Length: 2\r\n\r\n{}"))
        assertEquals("{}", received.poll(10, TimeUnit.SECONDS))
        assertNull("nothing more was handed on", received.poll(300, TimeUnit.MILLISECONDS))

        // a second project cannot have the port: its listener stays off, and says so
        val other = TaskListener(project)
        other.install { }
        assertFalse(other.isListening)
        assertFalse(other.start())

        // off: nothing listens, and the switch shows it
        action.setSelected(on, false)
        assertFalse(listener.isListening)
        val off = event(action)
        action.update(off)
        assertFalse(action.isSelected(off))
        assertEquals("Tasks from Browser: Off", off.presentation.text)
        assertNotSame(iconWhenOn, off.presentation.icon)
        try {
            post(payload)
            fail("nothing should be listening")
        } catch (expected: ConnectException) {
        }

        // now the other one can take the port, and this one cannot until it is released
        assertTrue(other.start())
        action.setSelected(off, true)
        assertFalse(listener.isListening)
        other.stop()
        action.setSelected(off, true)
        assertTrue(listener.isListening)
        assertEquals(200, post("json\n{\"again\": true}"))
        assertEquals("json\n{\"again\": true}", received.poll(10, TimeUnit.SECONDS))
        listener.stop()
    }
}
