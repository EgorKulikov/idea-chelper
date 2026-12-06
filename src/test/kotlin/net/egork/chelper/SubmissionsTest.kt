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

    fun testFailure() {
        val output = SubmitterOutput()
        output.standardOutput("Logging in\n")
        output.standardError("Login failed: bad password\n")
        output.finished(1)
        assertEquals(Outcome.FAILED, output.outcome)
        assertEquals("Login failed: bad password", output.status)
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

        submissions.clearFinished()
        assertTrue(submissions.submissions.isEmpty())
    }
}
