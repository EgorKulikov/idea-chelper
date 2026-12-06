package net.egork.chelper

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.xmlb.XmlSerializer
import net.egork.chelper.submit.Outcome
import net.egork.chelper.submit.Submissions
import net.egork.chelper.submit.SubmitterOutput
import java.io.File

/**
 * Following the submitter tool: its event lines, its plain output when there are none, and the history
 * of submissions kept by the project.
 */
class SubmissionsTest : BasePlatformTestCase() {
    private val esc = "\u001B"

    fun testEvents() {
        val output = SubmitterOutput()
        output.standardOutput("Submitting\n")
        // event lines can arrive in pieces
        output.standardError("##submitter {\"event\":\"submitted\",\"url\":\"https://judge/s/1\"}\n##subm")
        assertEquals("https://judge/s/1", output.submissionUrl)
        assertTrue(output.standardError("itter {\"event\":\"progress\",\"text\":\"Running on test 5\"}\n"))
        assertEquals("Running on test 5", output.status)
        assertEquals(Outcome.PENDING, output.outcome)
        output.standardOutput("Submission url: https://judge/s/1\n$esc[38;5;11mRunning on test 5$esc[0m")
        output.standardError("##submitter {\"event\":\"verdict\",\"outcome\":\"rejected\",\"text\":\"Wrong Answer on test 7\"}\n")
        assertEquals(Outcome.REJECTED, output.outcome)
        assertEquals("Wrong Answer on test 7", output.status)
        // the breakdown that follows the verdict changes nothing
        output.standardOutput("\b\b\b\b\b\b\b\b\b\b\b\b\b\b\b\b\b                 \b\b\b\b\b\b\b\b\b\b\b\b\b\b\b\b\b")
        output.standardOutput("$esc[38;5;9mWrong Answer on test 7$esc[0m\n$esc[38;5;10m  Group 1: Accepted$esc[0m\n")
        output.finished(0)
        assertEquals(Outcome.REJECTED, output.outcome)
        assertEquals("Wrong Answer on test 7", output.status)
        assertEquals("Submitting\nSubmission url: https://judge/s/1\nWrong Answer on test 7\n  Group 1: Accepted\n",
            output.log.toString())
    }

    fun testSubmissionWithoutAPage() {
        val output = SubmitterOutput()
        assertTrue(output.standardError("##submitter {\"event\":\"submitted\",\"id\":\"abc\"}\n"))
        assertNull(output.submissionUrl)
        assertEquals("Submitted", output.status)
        output.standardError("##submitter {\"event\":\"verdict\",\"outcome\":\"partial\",\"text\":\"Wrong Answer (75/475)\"}\n")
        output.finished(0)
        assertEquals(Outcome.PARTIAL, output.outcome)
        assertEquals("Wrong Answer (75/475)", output.status)
    }

    fun testPlainOutputWithColours() {
        val output = SubmitterOutput()
        output.standardOutput("Submission url: https://judge/s/2\n$esc[38;5;11mTesting$esc[0m")
        assertEquals("Testing", output.status)
        assertEquals("https://judge/s/2", output.submissionUrl)
        output.standardOutput("\b\b\b\b\b\b\b       \b\b\b\b\b\b\b$esc[38;5;3mPartial (40/100)$esc[0m\n$esc[38;5;9m  Group 2: failed$esc[0m\n")
        output.finished(0)
        assertEquals(Outcome.PARTIAL, output.outcome)
        assertEquals("Partial (40/100)", output.status)
    }

    fun testPlainOutputWithoutColours() {
        val accepted = SubmitterOutput()
        accepted.standardOutput("Logging in\nSubmitting\nSubmission url: https://judge/s/3\nAccepted\n")
        accepted.finished(0)
        assertEquals(Outcome.ACCEPTED, accepted.outcome)
        assertEquals("Accepted", accepted.status)

        val rejected = SubmitterOutput()
        rejected.standardOutput("Submitting\nTime Limit Exceeded on test 3\nSubmission url: https://judge/s/4\n")
        rejected.finished(0)
        assertEquals(Outcome.REJECTED, rejected.outcome)
        assertEquals("Time Limit Exceeded on test 3", rejected.status)
        assertEquals("https://judge/s/4", rejected.submissionUrl)

        val unclear = SubmitterOutput()
        unclear.standardOutput("Submitting\nSomething else\n")
        unclear.finished(0)
        assertEquals(Outcome.UNKNOWN, unclear.outcome)
        assertEquals("Something else", unclear.status)
    }

    fun testOutputInArbitraryPieces() {
        // however the output is cut into pieces, escape sequences included, the result is the same
        val stdout = "Submission url: https://judge/s/2\n$esc[38;5;11mTesting$esc[0m" +
            "\b\b\b\b\b\b\b       \b\b\b\b\b\b\b$esc[38;5;9mWrong Answer on test 3$esc[0m\n$esc[38;5;10m  Group 1: ok$esc[0m\n"
        for (cut in 1 until stdout.length) {
            val output = SubmitterOutput()
            output.standardOutput(stdout.substring(0, cut))
            output.standardOutput(stdout.substring(cut))
            output.finished(0)
            assertEquals("cut at $cut", Outcome.REJECTED, output.outcome)
            assertEquals("cut at $cut", "Wrong Answer on test 3", output.status)
            assertEquals("cut at $cut", "https://judge/s/2", output.submissionUrl)
        }
        val byCharacter = SubmitterOutput()
        stdout.forEach { byCharacter.standardOutput(it.toString()) }
        byCharacter.finished(0)
        assertEquals(Outcome.REJECTED, byCharacter.outcome)
        assertEquals("Submission url: https://judge/s/2\nWrong Answer on test 3\n  Group 1: ok\n", byCharacter.log.toString())
    }

    fun testAddressesMustBeWebAddresses() {
        val output = SubmitterOutput()
        output.standardError("##submitter {\"event\":\"submitted\",\"url\":\"file:///etc/passwd\"}\n")
        assertNull(output.submissionUrl)
        output.standardOutput("Submission url: javascript:alert(1)\n")
        assertNull(output.submissionUrl)
        assertTrue(net.egork.chelper.submit.Web.isWebAddress("https://codeforces.com/contest/1/problem/A"))
        assertFalse(net.egork.chelper.submit.Web.isWebAddress("file:///x#http://codeforces.com"))
        assertFalse(net.egork.chelper.submit.Web.isWebAddress("-flag"))
        assertFalse(net.egork.chelper.submit.Web.isWebAddress(null))
    }

    fun testLongOutputIsBounded() {
        val output = SubmitterOutput()
        repeat(5000) { output.standardOutput("line number $it of a very chatty submitter\n") }
        output.standardOutput("x".repeat(100000))
        output.standardError("y".repeat(100000))
        output.standardOutput("\nAccepted\n")
        output.finished(0)
        assertTrue("log of ${output.log.length} characters", output.log.length <= 30000)
        assertTrue(output.log.endsWith("Accepted\n"))
    }

    fun testFailure() {
        val output = SubmitterOutput()
        output.standardOutput("Logging in\n")
        output.standardError("Login failed: bad password\n")
        output.finished(1)
        assertEquals(Outcome.FAILED, output.outcome)
        assertEquals("Login failed: bad password", output.status)
    }

    fun testSubmittersEndWithTheProject() {
        if (!File("/bin/sh").exists()) {
            return
        }
        // not the project's own instance: that one has to live on for the other tests
        val submissions = Submissions(project)
        submissions.sound = false
        val marker = File.createTempFile("chelper-submitter", ".txt")
        marker.delete()
        submissions.submit("A. Slow", "", GeneralCommandLine("sh", "-c", "sleep 3; echo done > '${marker.path}'"))
        assertEquals(Outcome.PENDING, submissions.submissions.single().outcome())
        submissions.dispose()
        Thread.sleep(4000)
        assertFalse("the submitter was stopped with the project", marker.exists())
        // and nothing is started for a project that is gone
        submissions.submit("B. Late", "", GeneralCommandLine("sh", "-c", "echo done > '${marker.path}'"))
        Thread.sleep(500)
        assertFalse(marker.exists())
        assertEquals(1, submissions.submissions.size)
    }

    fun testHistory() {
        val submissions = Submissions.of(project)
        submissions.sound = false
        var notified = 0
        submissions.addListener { notified++ }
        if (File("/bin/sh").exists()) {
            val script = "echo Submitting; echo '##submitter {\"event\":\"submitted\",\"url\":\"https://judge/s/5\"}' >&2; " +
                "echo '##submitter {\"event\":\"verdict\",\"outcome\":\"accepted\",\"text\":\"Accepted\"}' >&2; echo Accepted"
            submissions.submit("A. First", "https://judge/p/A", GeneralCommandLine("sh", "-c", script))
            submissions.submit("B. Second", "https://judge/p/B", GeneralCommandLine("sh", "-c", "echo 'No such contest' >&2; exit 1"))
            val deadline = System.currentTimeMillis() + 20000
            while (submissions.submissions.any { !it.outcome().isFinal } && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
            }
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            val all = submissions.submissions
            assertEquals(listOf("B. Second", "A. First"), all.map { it.task })
            assertEquals(Outcome.FAILED, all[0].outcome())
            assertEquals("No such contest", all[0].status)
            assertEquals(Outcome.ACCEPTED, all[1].outcome())
            assertEquals("https://judge/s/5", all[1].submissionUrl)
            assertTrue(all[1].time > 0 && notified > 0)
        }
        submissions.submit("C. Third", "", GeneralCommandLine("/no/such/submitter-binary"))
        val failed = submissions.submissions[0]
        assertEquals(Outcome.FAILED, failed.outcome())
        assertTrue(failed.status, failed.status.startsWith("Could not start submitter"))

        // the history survives being saved and loaded
        val element = XmlSerializer.serialize(submissions.state)
        val loaded = XmlSerializer.deserialize(element, Submissions.Saved::class.java)
        assertEquals(submissions.submissions.map { it.task to it.outcome }, loaded.submissions.map { it.task to it.outcome })
        assertFalse(loaded.sound)

        // a submission that was being judged when the IDE closed is not followed any more
        val interrupted = Submissions.Saved()
        interrupted.submissions.add(net.egork.chelper.submit.Submission().also {
            it.task = "D. Fourth"
            it.outcome = Outcome.PENDING.name
            it.status = "Running on test 5"
        })
        val copy = submissions.state
        submissions.loadState(interrupted)
        assertEquals(Outcome.UNKNOWN, submissions.submissions.single().outcome())
        assertEquals("Not followed to the end: Running on test 5", submissions.submissions.single().status)
        // what is handed out for saving is a copy
        assertNotSame(submissions.submissions.single(), submissions.state.submissions.single())
        submissions.loadState(copy)

        if (File("/bin/sh").exists()) {
            // stopping a submission takes it away without a verdict; the history has a limit
            submissions.submit("E. Slow", "", GeneralCommandLine("sh", "-c", "sleep 30; echo Accepted"))
            val slow = submissions.submissions[0]
            assertEquals(Outcome.PENDING, slow.outcome())
            submissions.remove(slow)
            assertFalse(submissions.submissions.contains(slow))
            Thread.sleep(300)
            assertEquals("a stopped submission stays as it was", Outcome.PENDING, slow.outcome())
            repeat(205) { submissions.submit("F$it", "", GeneralCommandLine("sh", "-c", "exit 0")) }
            assertEquals(200, submissions.submissions.size)
            assertEquals("F204", submissions.submissions[0].task)
            val end = System.currentTimeMillis() + 30000
            while (submissions.submissions.any { !it.outcome().isFinal } && System.currentTimeMillis() < end) {
                Thread.sleep(20)
            }
        }
        submissions.clearFinished()
        assertTrue(submissions.submissions.isEmpty())
    }
}
