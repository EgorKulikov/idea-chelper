package net.egork.chelper

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.UiInterceptors
import com.intellij.util.ui.UIUtil
import com.intellij.util.xmlb.XmlSerializer
import net.egork.chelper.submit.Judge
import net.egork.chelper.submit.LoginAction
import net.egork.chelper.submit.LoginCredentials
import net.egork.chelper.submit.LoginCredentialsDialog
import net.egork.chelper.submit.Outcome
import net.egork.chelper.submit.Submission
import net.egork.chelper.submit.Submissions
import net.egork.chelper.submit.SubmitterOutput
import net.egork.chelper.submit.Web
import java.io.File
import java.util.Base64
import javax.swing.JLabel
import javax.swing.JPasswordField
import javax.swing.JTextField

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

    /**
     * A login has no verdict: it has worked if the submitter ended well, it is told of with what the
     * submitter said last, and it is a card of its own kind among the submissions.
     */
    fun testLogin() {
        val worked = SubmitterOutput(true)
        assertEquals("Logging in", worked.status)
        worked.standardOutput("Logging in to codechef\nAlready logged in\n")
        worked.finished(0)
        assertEquals(Outcome.ACCEPTED, worked.outcome)
        assertEquals("Already logged in", worked.status)
        val silent = SubmitterOutput(true)
        silent.finished(0)
        assertEquals(Outcome.ACCEPTED, silent.outcome)
        assertEquals(SubmitterOutput.LOGGED_IN, silent.status)
        val refused = SubmitterOutput(true)
        refused.standardError("Login failed: bad password\n")
        refused.finished(1)
        assertEquals(Outcome.FAILED, refused.outcome)
        assertEquals("Login failed: bad password", refused.status)
        // what it says while it runs is what the card says: a code to type in at the judge, which it then waits for
        val waiting = SubmitterOutput(true)
        assertTrue(waiting.standardOutput("Open https://judge.example/device and enter the code ABCD-1234\n"))
        assertEquals("Open https://judge.example/device and enter the code ABCD-1234", waiting.status)
        assertEquals(Outcome.PENDING, waiting.outcome)
        // one that could not keep the session ends well and says so: the card is not the green of a login that is kept
        waiting.standardOutput("Login successful\n")
        waiting.standardError("Warning: failed to save cookies to .submitter_cookies.json: read-only\n")
        waiting.finished(0)
        assertEquals(Outcome.PARTIAL, waiting.outcome)
        assertEquals("Warning: failed to save cookies to .submitter_cookies.json: read-only", waiting.status)
        // a submitter that cannot ask here: what to do instead is said of a login, not of a submission
        val mute = SubmitterOutput(true)
        mute.standardError("stdin is not a terminal\n")
        mute.finished(1)
        assertEquals(SubmitterOutput.LOGIN_NOT_ASKED, mute.status)
        // a submission that ends well and says no verdict has none
        val submitted = SubmitterOutput()
        submitted.standardOutput("Session saved\n")
        submitted.finished(0)
        assertEquals(Outcome.UNKNOWN, submitted.outcome)

        // The judges: each has a name of its own for the submitter, and is the judge of its own address,
        // the three of Yandex too; every site a submission goes to can be logged in to
        assertEquals(Judge.ALL.size, Judge.ALL.map { it.name }.toSet().size)
        for (judge in Judge.ALL) {
            assertTrue(judge.title, Web.isWebAddress(judge.address))
            assertSame(judge.title, judge, Judge.of(judge.address + "/problem/1"))
        }
        for (site in Web.SUBMITTER_SITES) {
            assertTrue(site, Judge.ALL.any { it.site == site })
        }
        assertEquals("codechef", Judge.of("https://www.codechef.com/problems/FLOW001")?.name)
        assertEquals("yandex", Judge.of("https://contest.yandex.ru/contest/3/problems/B")?.name)
        assertEquals("newyandex", Judge.of("https://new.contest.yandex.ru/contests/1/problem?id=2")?.name)
        assertEquals("coderun", Judge.of("https://coderun.yandex.ru/problem/x")?.name)
        assertNull(Judge.of("https://example.com/problem/1"))
        assertNull(Judge.of(""))
        assertNull(Judge.of(null))
        val codechef = Judge.of("https://www.codechef.com/problems/FLOW001")!!
        assertEquals(listOf("wsl", "--exec", "submitter", "login", "codechef"), Submissions.loginCommand("wsl --exec submitter", codechef))
        assertEquals(codechef, LoginAction.ordered(codechef)[0])
        assertEquals(Judge.ALL.size, LoginAction.ordered(codechef).size)
        assertEquals(Judge.ALL, LoginAction.ordered(null))
        // the action is there, in the menu of the plugin
        val actions = com.intellij.openapi.actionSystem.ActionManager.getInstance()
        assertTrue(actions.getAction("loginToJudge") is LoginAction)
        assertTrue((actions.getAction("CHelper.Menu") as com.intellij.openapi.actionSystem.DefaultActionGroup)
            .getChildren(actions).any { it is LoginAction })
        // The submitter of a project of any kind is the one its settings name, read as the settings are
        // elsewhere: a letter that is no ASCII is written as Java writes it
        val directory = com.intellij.openapi.util.io.FileUtil.createTempDirectory("log in", null)
        try {
        val settings = File(directory, "chelper.properties")
        assertEquals("submitter", LoginAction.submitterOf(settings))
        settings.writeBytes("submitterCommand=caf\u00e9 --fast\n".toByteArray(Charsets.ISO_8859_1))
        assertEquals("caf\u00e9 --fast", LoginAction.submitterOf(settings))
        // how it is started: in the directory of the project, with the judge named, and told that it can ask
        val line = LoginAction.commandLine(directory.path, "/opt/sub mitter/submitter --fast", codechef)
        assertEquals(listOf("/opt/sub", "mitter/submitter", "--fast", "login", "codechef"), listOf(line.exePath) + line.parametersList.list)
        assertEquals(directory, line.workDirectory)
        assertEquals("ask", line.environment[Submissions.EVENTS_VARIABLE])
        assertNull(line.environment["WSLENV"])
        // a submitter inside WSL is given the variable through WSLENV, with what was named there already
        assertEquals(mapOf(Submissions.EVENTS_VARIABLE to "ask", "WSLENV" to "A/p:B:SUBMITTER_EVENTS/u"),
            Submissions.environment(listOf("C:\\Windows\\System32\\wsl.exe", "--exec", "submitter"), "A/p:SUBMITTER_EVENTS:B"))
        assertEquals(mapOf(Submissions.EVENTS_VARIABLE to "ask", "WSLENV" to "SUBMITTER_EVENTS/u"), Submissions.environment(listOf("wsl", "submitter"), null))
        assertEquals(mapOf(Submissions.EVENTS_VARIABLE to "ask"), Submissions.environment(listOf("submitter"), "A"))
        // And started for real, by a submitter whose path has a space in it: what it is given, where, and
        // what it is told. A login that works makes no sound, one that fails does
        if (!missing("$test: a login that is started", Tools.noPython())) {
            val marker = File(directory, "started.json")
            val script = File(directory, "the submitter.py")
            script.writeText("import json, os, sys\nwith open(sys.argv[1], 'w') as marker:\n" +
                "    json.dump({'arguments': sys.argv[2:], 'directory': os.getcwd(), 'events': os.environ.get('SUBMITTER_EVENTS')}, marker)\n" +
                "sys.exit(0 if sys.argv[-1] == 'codechef' else 1)\n")
            val submissions = Submissions(project)
            val sounded = ArrayList<Outcome>()
            submissions.announced = { sounded.add(it) }
            submissions.sound = false
            try {
                val submitter = "${Tools.python} \"${script.path}\" \"${marker.path}\""
                submissions.login(codechef, LoginAction.commandLine(directory.path, submitter, codechef))
                until("the login to end") { submissions.submissions[0].outcome().isFinal }
                assertEquals(submissions.submissions[0].log, Outcome.ACCEPTED, submissions.submissions[0].outcome())
                val started = com.google.gson.JsonParser.parseString(marker.readText()).asJsonObject
                assertEquals(listOf("login", "codechef"), started["arguments"].asJsonArray.map { it.asString })
                assertEquals(directory.canonicalPath, File(started["directory"].asString).canonicalPath)
                assertEquals("ask", started["events"].asString)
                assertEquals(emptyList<Outcome>(), sounded)
                val other = Judge.ALL.first { it.name == "atcoder" }
                submissions.login(other, LoginAction.commandLine(directory.path, submitter, other))
                until("the other login to fail") { submissions.submissions[0].outcome().isFinal }
                assertEquals(Outcome.FAILED, submissions.submissions[0].outcome())
                assertEquals(listOf(Outcome.FAILED), sounded)
            } finally {
                submissions.dispose()
            }
        }
        // The file of the sessions is told of where git would take it: in a repository that does not ignore it
        assertFalse(Submissions.sessionsAreTracked(directory.path))
        assertFalse(Submissions.sessionsAreTracked(null))
        if (Tools.available("git", "--version")) {
            assertEquals(0, ProcessBuilder("git", "init", "-q").directory(directory).redirectErrorStream(true).start().waitFor())
            assertTrue(Submissions.sessionsAreTracked(directory.path))
            File(directory, ".gitignore").writeText("# as a new project has it\n${Submissions.SESSIONS}\n")
            assertFalse(Submissions.sessionsAreTracked(directory.path))
        }
        } finally {
            directory.deleteRecursively()
        }

        // followed as a submission is, and asked through the same dialogs, under its own title
        if (!missing("$test: following a login that runs", Tools.noShell())) {
            val submissions = Submissions(project)
            submissions.sound = false
            val asked = ArrayList<String>()
            submissions.answerer = { _, title, question ->
                asked.add("$title: ${question.text}")
                "secret"
            }
            try {
                val script = "echo '##submitter {\"event\":\"ask\",\"field\":\"password\",\"kind\":\"secret\",\"site\":\"codechef\",\"text\":\"Enter your password\"}' >&2; " +
                    "read answer; test \"\$answer\" = '\"secret\"' || exit 3; echo Session saved"
                submissions.login(codechef, GeneralCommandLine("sh", "-c", script).withEnvironment(Submissions.EVENTS_VARIABLE, Submissions.EVENTS))
                val login = submissions.submissions[0]
                until("the login to end") { login.outcome().isFinal }
                assertEquals(login.log, Outcome.ACCEPTED, login.outcome())
                assertEquals("Log in to CodeChef", login.task)
                assertTrue(login.login)
                assertEquals("Session saved", login.status)
                assertEquals(listOf("Log in to CodeChef: Enter your password"), asked)
                assertEquals("Log in to CodeChef", Submissions.doing(login))
                submissions.login(codechef, GeneralCommandLine("sh", "-c", "echo 'No such user' >&2; exit 1"))
                val failed = submissions.submissions[0]
                until("the login to fail") { failed.outcome().isFinal }
                assertEquals(Outcome.FAILED, failed.outcome())
                assertEquals("No such user", failed.status)
                // kept with the history as a login, without what the submitter printed
                assertTrue(login.log, login.log.contains("Session saved"))
                val loaded = XmlSerializer.deserialize(XmlSerializer.serialize(submissions.state), Submissions.Saved::class.java)
                assertEquals(listOf(true, true), loaded.submissions.map { it.login })
                assertEquals(listOf("", ""), loaded.submissions.map { it.log })
                // nor what it said last, which may name the user or quote the judge: how it ended, in our words
                assertEquals(listOf("Login failed", SubmitterOutput.LOGGED_IN), loaded.submissions.map { it.status })
                assertEquals("Logging in", Submissions.keptLoginStatus(Outcome.PENDING))
                val again = Submissions(project)
                again.loadState(loaded)
                assertEquals(listOf(true, true), again.submissions.map { it.login })
                again.dispose()
            } finally {
                submissions.dispose()
            }
        }
        val ordinary = Submission()
        ordinary.task = "A. Sum"
        assertEquals("Submitting A. Sum", Submissions.doing(ordinary))
    }

    fun testFailure() {
        val output = SubmitterOutput()
        output.standardOutput("Logging in\n")
        output.standardError("Login failed: bad password\n")
        output.finished(1)
        assertEquals(Outcome.FAILED, output.outcome)
        assertEquals("Login failed: bad password", output.status)
    }

    /** Waits, with the events of the UI thread going on, for what other threads are to bring about. */
    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15000
        while (!condition()) {
            assertTrue("it did not happen: $what", System.currentTimeMillis() < end)
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            Thread.sleep(20)
        }
    }

    fun testQuestionsOfTheSubmitter() {
        val output = SubmitterOutput()
        output.standardError("##submitter {\"detail\":\"Generate an API key at https://example.com/developer\",\"event\":\"ask\",\"field\":\"auth\"," +
            "\"kind\":\"choice\",\"site\":\"yosupo\",\"text\":\"How\",\"options\":[\"Log in\",\"Anonymously\"]}\n")
        assertEquals("Waiting for your answer", output.status)
        assertTrue(output.hasQuestion())
        val question = output.takeQuestion()!!
        assertEquals("choice", question.kind)
        assertEquals("auth", question.field)
        assertEquals("How", question.text)
        assertEquals(listOf("Log in", "Anonymously"), question.options)
        assertEquals("Generate an API key at https://example.com/developer", question.detail)
        assertEquals("yosupo", question.site)
        assertNull(output.takeQuestion())
        output.answered()
        assertEquals("Submitting", output.status)

        // an answer is a line with one JSON value; no answer, and one that cannot be one, is null
        assertEquals("1", question.line("1"))
        assertNull(question.line("2"))
        assertEquals("null", question.line(null))
        val text = SubmitterOutput.Question("secret", "Password", emptyList(), "", "toph")
        assertEquals("\"pass \\\"word\\\"\\\\\"", text.line("pass \"word\"\\"))
        assertNull(text.line("  "))
        val paste = SubmitterOutput.Question("paste", "Paste the JSON cookies array", emptyList(), "", "atcoder")
        assertEquals("[{\"name\":\"a\",\"value\":\"b\"}]", paste.line("[\n  {\"name\": \"a\",\n   \"value\": \"b\"}\n]\n"))
        assertNull(paste.line("[{\"name\":"))
        assertNull(paste.line("{\"name\": 1}"))

        // what the tool says of an answer it could not use is the status when it gives up
        val refused = SubmitterOutput()
        refused.standardError("##submitter {\"event\":\"error\",\"reason\":\"no_answer\",\"text\":\"No answer was given\"}\n")
        refused.standardError("some other line\n")
        refused.finished(1)
        assertEquals(Outcome.FAILED, refused.outcome)
        assertEquals("No answer was given", refused.status)

        // a submitter that cannot ask through the IDE: the one that needs a terminal says what to do
        val old = SubmitterOutput()
        old.standardError("called `Result::unwrap()` on an `Err` value: IO(Custom { kind: NotConnected, error: \"not a terminal\" })\n")
        old.finished(101)
        assertEquals(Outcome.FAILED, old.outcome)
        assertEquals(SubmitterOutput.NOT_LOGGED_IN, old.status)
        // and the one that waits for cookies is noticed
        val waiting = SubmitterOutput()
        waiting.standardOutput("Paste the JSON cookies array:\n")
        assertTrue(waiting.waitsForPaste)
        waiting.standardError("##submitter {\"event\":\"ask\",\"kind\":\"paste\",\"text\":\"Paste the JSON cookies array\"}\n")
        assertFalse(waiting.waitsForPaste)
    }

    private val ask = "##submitter {\"event\":\"ask\",\"kind\":\"text\",\"text\":\"Login\"}\n"

    /** The wait for a paste is given up in one step, and only if the tool has not asked in the meantime. */
    fun testGivingUpOnAToolThatWaitsForAPaste() {
        // one that asked before the time was up is not given up, and its question stands
        val asking = SubmitterOutput()
        asking.standardOutput("Paste the JSON cookies array:\n")
        assertTrue(asking.waitsForPaste)
        asking.standardError(ask)
        assertFalse(asking.giveUpWaitingForPaste())
        assertEquals(Outcome.PENDING, asking.outcome)
        assertEquals("Waiting for your answer", asking.status)
        assertTrue(asking.hasQuestion())
        // one that just waits is: it has failed, and what it asks from then on is asked of nobody
        val old = SubmitterOutput()
        old.standardOutput("Paste the JSON cookies array:\n")
        assertTrue(old.giveUpWaitingForPaste())
        assertEquals(Outcome.FAILED, old.outcome)
        assertEquals(SubmitterOutput.NOT_LOGGED_IN, old.status)
        assertTrue(old.isOver)
        old.standardError(ask)
        assertFalse("a question after it was given up", old.hasQuestion())
        assertEquals(SubmitterOutput.NOT_LOGGED_IN, old.status)
        assertFalse("given up once", old.giveUpWaitingForPaste())
        // one that never waited is left alone
        assertFalse(SubmitterOutput().giveUpWaitingForPaste())
    }

    /** A question of a tool that is gone is not asked. */
    fun testQuestionsEndWithTheSubmitter() {
        val exited = SubmitterOutput()
        exited.standardError(ask)
        assertTrue(exited.hasQuestion())
        exited.finished(1)
        assertFalse(exited.hasQuestion())
        assertNull(exited.takeQuestion())
        assertTrue(exited.isOver)
        exited.standardError(ask)
        assertFalse(exited.hasQuestion())

        // also when it had its verdict already, and when it was stopped
        val judged = SubmitterOutput()
        judged.standardError("##submitter {\"event\":\"verdict\",\"outcome\":\"accepted\",\"text\":\"Accepted\"}\n" + ask)
        assertTrue(judged.hasQuestion())
        judged.finished(0)
        assertFalse(judged.hasQuestion())
        assertEquals(Outcome.ACCEPTED, judged.outcome)
        val stopped = SubmitterOutput()
        stopped.standardError(ask)
        stopped.failed("stopped")
        assertFalse(stopped.hasQuestion())
        assertEquals("stopped", stopped.status)

        // the answer to one question does not make the next one answered
        val twice = SubmitterOutput()
        twice.standardError(ask)
        assertNotNull(twice.takeQuestion())
        twice.standardError(ask)
        twice.answered()
        assertEquals("Waiting for your answer", twice.status)
        assertNotNull(twice.takeQuestion())
        twice.answered()
        assertEquals("Submitting", twice.status)
    }

    /** How the plugin runs the submitter: what it is given, where, and that it may ask the IDE. */
    fun testHowTheSubmitterIsRun() {
        val url = "https://codeforces.com/contest/1/problem/A"
        // a Java or Kotlin project
        val directory = com.intellij.openapi.util.io.FileUtil.createTempDirectory("chelper-submit", null)
        try {
            val file = File(directory, "output/Main.kt").path
            val jvm = net.egork.chelper.actions.SubmitAction.submitterCommandLine(directory.path, "my-submitter", url, "kotlin", file)
            assertEquals("my-submitter", jvm.exePath)
            assertEquals(listOf(url, "kotlin", file), jvm.parametersList.list)
            assertEquals(directory, jvm.workDirectory)
            assertEquals(mapOf("SUBMITTER_EVENTS" to "ask"), jvm.environment)
            assertEquals(Charsets.UTF_8, jvm.charset)
            // the submitter is a command line: double quotes keep a word together, as in the arguments for
            // the build, and what is told follows its words
            val words = net.egork.chelper.actions.SubmitAction.submitterCommandLine(directory.path,
                "\"my tools/submitter\" --profile \"second one\" it's", url, "kotlin", file)
            assertEquals("my tools/submitter", words.exePath)
            assertEquals(listOf("--profile", "second one", "it's", url, "kotlin", file), words.parametersList.list)
            assertEquals(listOf("C:\\tools\\submitter.exe"), Submissions.command("C:\\tools\\submitter.exe"))
            assertEquals(listOf(""), Submissions.command(""))
        } finally {
            directory.deleteRecursively()
        }

        // a Rust, C++ or Python one
        val root = File(project.basePath!!)
        val holder = project.getService(net.egork.chelper.rust.RustWorkspace.Holder::class.java)
        try {
            File(root, "tools").mkdirs()
            File(root, "tools/chelper.py").writeText("")
            File(root, "chelper.properties").writeText("language=python\nsubmitterCommand=my-submitter\npythonSubmitLanguage=python3\n")
            holder.forget()
            val workspace = net.egork.chelper.rust.RustWorkspace.of(project)!!
            val line = net.egork.chelper.rust.RustActions.submitterCommandLine(workspace, url, "build/chelper/1/main.py")
            assertEquals("my-submitter", line.exePath)
            assertEquals(listOf(url, "python3", "build/chelper/1/main.py"), line.parametersList.list)
            assertEquals(root.canonicalFile, line.workDirectory.canonicalFile)
            assertEquals(mapOf("SUBMITTER_EVENTS" to "ask"), line.environment)
            assertEquals(Charsets.UTF_8, line.charset)
            // a command line here too, split the same way
            File(root, "chelper.properties").writeText("language=python\nsubmitterCommand=wsl.exe \"my submitter\" -v\npythonSubmitLanguage=python3\n")
            holder.forget()
            val words = net.egork.chelper.rust.RustActions.submitterCommandLine(net.egork.chelper.rust.RustWorkspace.of(project)!!,
                url, "build/chelper/1/main.py")
            // on Windows a program named with no directory is found in PATH: the platform would look for it elsewhere
            assertEquals("wsl.exe", File(words.exePath).name)
            assertEquals(listOf("my submitter", "-v", url, "python3", "build/chelper/1/main.py"), words.parametersList.list)
        } finally {
            File(root, "tools").deleteRecursively()
            File(root, "chelper.properties").delete()
            holder.forget()
        }
    }

    /** A tool that asks for a paste without ending the line, as one that waits on that line does, is seen to wait. */
    fun testAPromptThatIsNotEndedIsSeen() {
        val waiting = SubmitterOutput()
        assertTrue(waiting.standardOutput("Paste the JSON cookies array: "))
        assertTrue(waiting.waitsForPaste)
        assertTrue(waiting.giveUpWaitingForPaste())
        assertEquals(SubmitterOutput.NOT_LOGGED_IN, waiting.status)
        // a line that goes on to be another was no question
        val other = SubmitterOutput()
        other.standardOutput("Paste the JSON cookies array:")
        assertTrue(other.waitsForPaste)
        other.standardOutput(" or press Enter")
        assertFalse(other.waitsForPaste)
        other.standardOutput("\n")
        assertFalse(other.waitsForPaste)
        assertFalse(other.giveUpWaitingForPaste())
        // however it arrives, and ended or not
        val pieces = SubmitterOutput()
        "Paste the JSON cookies array:".forEach { pieces.standardOutput(it.toString()) }
        assertTrue(pieces.waitsForPaste)
        pieces.standardOutput("\n")
        assertTrue(pieces.waitsForPaste)
        // one that has asked through the IDE prints the same, and is not taken for one that waits
        val asked = SubmitterOutput()
        asked.standardError(ask)
        asked.standardOutput("Paste the JSON cookies array:")
        assertFalse(asked.waitsForPaste)
        val asks = SubmitterOutput()
        asks.standardOutput("Paste the JSON cookies array:")
        asks.standardError(ask)
        assertFalse(asks.waitsForPaste)
        asks.standardOutput("\n")
        assertFalse(asks.waitsForPaste)
    }

    /** A paste that was none is asked for again only of a tool that still waits for it. */
    fun testAPasteIsNotAskedForAgainOfAToolThatIsGone() {
        val question = SubmitterOutput.Question("paste", "Paste the JSON cookies array", emptyList(), "", "atcoder")
        val shown = ArrayList<String>()
        val pasted = ArrayDeque(listOf("not json", "{\"an\": \"object\"}", "[]"))
        assertEquals("[]", Submissions.askForPaste("Paste", question, { true }) { shown.add(it); pasted.removeFirst() })
        assertEquals(3, shown.size)
        assertEquals("Paste", shown[0])
        assertTrue(shown[2], shown[1] == shown[2] && shown[2].startsWith("Paste\n\nThat was not a JSON array"))
        // no answer is no answer
        assertNull(Submissions.askForPaste("Paste", question, { true }) { null })
        // the tool went while the dialog was up: what was pasted is none, and nothing more is asked
        shown.clear()
        var waiting = true
        assertNull(Submissions.askForPaste("Paste", question, { waiting }) { shown.add(it); waiting = false; "not json" })
        assertEquals(1, shown.size)
        // and it is asked nothing if it went before
        assertNull(Submissions.askForPaste("Paste", question, { false }) { shown.add(it); "[]" })
        assertEquals(1, shown.size)
    }

    /**
     * A stand-in for the submitter, for sh: it asks only if it was told that it may, the way the real one
     * is told, and takes for an answer only the line an answer is, which it checks to the letter. Its
     * first argument, the address of the problem, says what it plays.
     */
    private val standIn = """
        fail() { echo "@1" >&2; exit 1; }
        case ",@SUBMITTER_EVENTS," in *,ask,*) ;; *) fail "it may not ask: SUBMITTER_EVENTS is @{SUBMITTER_EVENTS:-not set}" ;; esac
        ask() { echo "##submitter @1" >&2; IFS= read -r answer || fail "no answer came"; }
        case "@1" in
        */login)
            ask '{"event":"ask","kind":"text","text":"Login","site":"toph","detail":"Log in at example.com"}'
            [ "@answer" = '"egor"' ] || fail "the login came as @answer"
            ask '{"event":"ask","kind":"secret","text":"Password"}'
            [ "@answer" = '"pass \"word\""' ] || fail "the secret did not come as a JSON string"
            ask '{"event":"ask","kind":"choice","text":"How","options":["Log in","Anonymously"]}'
            [ "@answer" = 1 ] || fail "the choice came as @answer"
            ask '{"event":"ask","kind":"paste","text":"Paste the JSON cookies array"}'
            [ "@answer" = '[{"name":"a","value":"b"}]' ] || fail "the cookies came as @answer"
            echo '##submitter {"event":"verdict","outcome":"accepted","text":"all four as they are to be"}' >&2 ;;
        */cancel)
            ask '{"event":"ask","kind":"text","text":"Login"}'
            [ "@answer" = null ] || fail "no answer came as @answer"
            echo '##submitter {"event":"error","reason":"no_answer","text":"No answer was given"}' >&2
            exit 1 ;;
        */cookies)
            echo 'Paste the JSON cookies array:'
            while [ ! -f "@CHELPER_TEST_GO" ]; do sleep 0.05 2>/dev/null || sleep 1; done
            ask '{"event":"ask","kind":"paste","text":"Paste the JSON cookies array"}'
            [ "@answer" = '[]' ] || fail "the cookies came as @answer"
            echo '##submitter {"event":"verdict","outcome":"accepted","text":"asked and answered"}' >&2 ;;
        *) fail "what is @1" ;;
        esac
    """.trimIndent().replace('@', '$') + "\n"

    private val test: String get() = "${javaClass.simpleName}.$name"

    private val codechefUrl = "https://www.codechef.com/problems/FLOW001"
    private val loginValue = " user\"\\é "
    private val passwordValue = " pass\"\\密\t "

    fun testOneCredentialFormForSubmission() = checkCredentialForm(login = false)

    fun testOneCredentialFormForLogin() = checkCredentialForm(login = true)

    private fun checkCredentialForm(login: Boolean) {
        if (missing(test, Tools.noPython())) {
            return
        }
        val submissions = Submissions(project).apply { sound = false }
        val judges = listOf(
            "codechef" to codechefUrl,
            "ucup" to "https://contest.ucup.ac/contest/1/problem/1",
            "uoj" to "https://uoj.ac/problem/1",
            "toph" to "https://toph.co/p/a",
            "yosupo" to "https://judge.yosupo.jp/problem/aplusb",
        )
        try {
            for ((site, url) in judges) {
                val judge = Judge.ALL.single { it.name == site }
                val individual = ArrayList<Pair<String, String?>>()
                val forms = ArrayList<Pair<String, String>>()
                val enteredPassword = passwordValue.toCharArray()
                submissions.answerer = { _, _, question ->
                    individual.add(question.kind to question.field)
                    if (question.field == "auth") "0" else null
                }
                submissions.credentialAnswerer = { _, namedJudge, question ->
                    forms.add(namedJudge.title to question.detail)
                    LoginCredentials(loginValue, enteredPassword)
                }
                val steps = buildList {
                    if (site == "yosupo") {
                        val choice = credentialQuestion("choice", "auth", site).apply {
                            add("options", Gson().toJsonTree(listOf("Log in", "Anonymously")))
                        }
                        add(choice to 0)
                    }
                    add(credentialQuestion("text", "login", site) to loginValue)
                    add(credentialQuestion("secret", "password", site) to passwordValue)
                }
                val line = credentialScript(*steps.toTypedArray(), login = login)
                if (login) {
                    submissions.login(judge, line)
                } else {
                    submissions.submit("A. Login needed for ${judge.title}", url, line)
                }
                val entry = submissions.submissions.first()
                assertAccepted(submissions, entry)
                assertEquals(site, listOf(judge.title to "Use your <account> & password"), forms)
                assertEquals(site, if (site == "yosupo") listOf("choice" to "auth") else emptyList(), individual)
                assertTrue("the consumed password was cleared", enteredPassword.all { it == '\u0000' })
                assertEquals("", entry.log)
                assertEquals("", submissions.state.submissions.first().log)
            }
        } finally {
            submissions.dispose()
        }
    }

    fun testCancellingCredentialFormSendsNull() {
        if (missing(test, Tools.noPython())) {
            return
        }
        val submissions = Submissions(project).apply { sound = false }
        val judge = Judge.ALL.single { it.name == "codechef" }
        val individual = ArrayList<String>()
        submissions.answerer = { _, _, question -> individual.add(question.kind); null }
        try {
            for (login in listOf(false, true)) {
                val dialogs = ArrayList<String>()
                interceptCredentialForm(DialogWrapper.CANCEL_EXIT_CODE) { dialog ->
                    val (user, password) = credentialFields(dialog)
                    user.text = loginValue
                    password.text = passwordValue
                    dialogs.add(dialog.title)
                }
                val line = credentialScript(credentialQuestion("text", "login") to null, login = login)
                if (login) {
                    submissions.login(judge, line)
                } else {
                    submissions.submit("A. Cancelled", codechefUrl, line)
                }
                val entry = submissions.submissions.first()
                until("the submitter ends after cancellation") { submissions.followed == 0 }
                assertEquals(Outcome.FAILED, entry.outcome())
                assertEquals("No answer was given", entry.status)
                assertEquals(listOf("Log in to CodeChef"), dialogs)
                assertTrue("no separate prompts", individual.isEmpty())
            }
        } finally {
            submissions.dispose()
        }
    }

    fun testPasswordOnlyAnswersTheNextMatchingQuestion() {
        if (missing(test, Tools.noPython())) {
            return
        }
        val submissions = Submissions(project).apply { sound = false }
        val normal = "individual reply"
        val following = listOf(
            credentialQuestion("secret", "password") to passwordValue,
            credentialQuestion("secret", "token") to normal,
            credentialQuestion("secret", "password", site = "toph") to normal,
            credentialQuestion("text", "hint") to normal,
            credentialQuestion("secret", null) to normal,
        )
        try {
            for ((next, expected) in following) {
                val entered = passwordValue.toCharArray()
                submissions.credentialAnswerer = { _, _, _ -> LoginCredentials(loginValue, entered) }
                submissions.answerer = { _, _, _ ->
                    assertTrue("the pending password was cleared before asking", entered.all { it == '\u0000' })
                    normal
                }
                submissions.submit("A. Next question", codechefUrl, credentialScript(
                    credentialQuestion("text", "login") to loginValue,
                    next to expected,
                    credentialQuestion("secret", "password") to normal,
                ))
                assertAccepted(submissions, submissions.submissions.first())
            }
        } finally {
            submissions.dispose()
        }
    }

    fun testLoginWithoutMatchingMetadataStaysSeparate() {
        if (missing(test, Tools.noPython())) {
            return
        }
        val submissions = Submissions(project).apply { sound = false }
        val standalone = listOf(
            codechefUrl to credentialQuestion("text", null),
            codechefUrl to credentialQuestion(null, "login"),
            codechefUrl to credentialQuestion("text", "login", site = ""),
            codechefUrl to credentialQuestion("text", "login", site = "toph"),
            "https://codeforces.com/problemset/problem/1/A" to credentialQuestion("text", "login", site = "codeforces"),
        )
        val asked = ArrayList<Pair<String, String?>>()
        val token = "test API token"
        submissions.credentialAnswerer = { _, judge, _ -> fail("Unexpected form for ${judge.title}"); null }
        submissions.answerer = { _, _, question ->
            asked.add(question.kind to question.field)
            if (question.field == "token") token else loginValue
        }
        try {
            for ((url, question) in standalone) {
                submissions.submit("A. Separate questions", url, credentialScript(question to loginValue))
                assertAccepted(submissions, submissions.submissions.first())
            }
            assertEquals(List(standalone.size) { "text" }, asked.map { it.first })
            asked.clear()
            submissions.submit("A. Kattis token", "https://open.kattis.com/problems/hello", credentialScript(
                credentialQuestion("text", "login", site = "kattis") to loginValue,
                credentialQuestion("secret", "token", site = "kattis") to token,
            ))
            assertAccepted(submissions, submissions.submissions.first())
            assertEquals(listOf("text" to "login", "secret" to "token"), asked)
        } finally {
            submissions.dispose()
        }
    }

    fun testPasswordStaysWithTheSubmitterThatAsked() = withPendingPassword { submissions, first, go, entered ->
        submissions.answerer = { _, _, _ -> "separate process" }
        submissions.submit("B. Other", codechefUrl, credentialScript(
            credentialQuestion("secret", "password") to "separate process",
        ))
        assertAccepted(submissions, submissions.submissions.first(), stillRunning = 1)
        go.writeText("")
        assertAccepted(submissions, first)
        assertTrue("the consumed password was cleared", entered.all { it == '\u0000' })
    }

    fun testRemovingSubmissionClearsPendingPassword() = withPendingPassword { submissions, entry, _, entered ->
        submissions.remove(entry)
        assertTrue("removing the submission cleared its password", entered.all { it == '\u0000' })
    }

    fun testDisposingSubmissionsClearsPendingPassword() = withPendingPassword { submissions, _, _, entered ->
        submissions.dispose()
        assertTrue("disposing the submissions cleared the password", entered.all { it == '\u0000' })
    }

    private fun withPendingPassword(check: (Submissions, Submission, File, CharArray) -> Unit) {
        if (missing(test, Tools.noPython())) {
            return
        }
        val submissions = Submissions(project).apply { sound = false }
        val directory = com.intellij.openapi.util.io.FileUtil.createTempDirectory("chelper-credential-test", null)
        val entered = passwordValue.toCharArray()
        submissions.credentialAnswerer = { _, _, _ -> LoginCredentials(loginValue, entered) }
        var process: Process? = null
        submissions.started = { _, handler -> process = handler.process }
        try {
            val go = File(directory, "go")
            submissions.submit("A. First", codechefUrl, credentialScript(
                credentialQuestion("text", "login") to loginValue,
                credentialQuestion("secret", "password") to passwordValue,
                pauseAfterLogin = go,
            ))
            submissions.started = null
            val first = submissions.submissions.single()
            until("the first submitter got the login") { submissions.state.submissions.single().status == "Login received" }
            assertTrue("the password is still pending", entered.concatToString() == passwordValue)
            check(submissions, first, go, entered)
            until("the paused submitter exits") { process?.isAlive == false }
        } finally {
            submissions.dispose()
            process?.takeIf { it.isAlive }?.destroyForcibly()
            directory.deleteRecursively()
        }
    }

    fun testCredentialFormValidatesAndClearsPasswordAfterOkAndCancel() = runInEdtAndWait {
        val judge = Judge.of(codechefUrl)!!
        val question = SubmitterOutput.Question("text", "Enter your login", emptyList(), "Use <account> & password", "codechef", "login")
        for (exit in listOf(DialogWrapper.OK_EXIT_CODE, DialogWrapper.CANCEL_EXIT_CODE)) {
            val dialog = LoginCredentialsDialog(project, judge, question)
            try {
                val (login, password) = credentialFields(dialog)
                val labels = UIUtil.findComponentsOfType(dialog.form, JLabel::class.java)
                assertTrue(dialog.title.contains("CodeChef"))
                assertTrue(login.isEditable && password.isEditable)
                assertTrue(password.echoCharIsSet())
                assertTrue(labels.any { it.labelFor === login } && labels.any { it.labelFor === password })
                assertTrue(labels.any { it.text?.contains("Use &lt;account&gt; &amp; password") == true })
                assertSame(login, dialog.preferredFocusedComponent)
                interceptCredentialForm(exit) { shown ->
                    assertSame(dialog, shown)
                    login.text = " "
                    assertSame(login, dialog.doValidate()?.component)
                    login.text = loginValue
                    password.text = " "
                    assertSame(password, dialog.doValidate()?.component)
                    password.text = passwordValue
                    assertNull(dialog.doValidate())
                }
                val credentials = dialog.ask()
                try {
                    if (exit == DialogWrapper.OK_EXIT_CODE) {
                        assertEquals(loginValue, credentials?.login)
                        assertTrue("the returned password matches the edited field",
                            credentials?.password?.contentEquals(passwordValue.toCharArray()) == true)
                    } else {
                        assertNull(credentials)
                    }
                    assertEquals(0, password.document.length)
                } finally {
                    credentials?.password?.fill('\u0000')
                }
            } finally {
                if (!dialog.isDisposed) dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
            }
        }
    }

    private fun credentialFields(dialog: LoginCredentialsDialog): Pair<JTextField, JPasswordField> {
        val password = UIUtil.findComponentsOfType(dialog.form, JPasswordField::class.java).single()
        val login = UIUtil.findComponentsOfType(dialog.form, JTextField::class.java).single { it !== password }
        return login to password
    }

    private fun interceptCredentialForm(exit: Int, edit: (LoginCredentialsDialog) -> Unit) {
        UiInterceptors.registerPossible(testRootDisposable,
            object : UiInterceptors.UiInterceptor<LoginCredentialsDialog>(LoginCredentialsDialog::class.java) {
                override fun doIntercept(dialog: LoginCredentialsDialog) {
                    try {
                        edit(dialog)
                    } finally {
                        dialog.close(exit)
                    }
                }
            })
    }

    private fun assertAccepted(submissions: Submissions, entry: Submission, stillRunning: Int = 0) {
        until("the submitter for ${entry.task} ends") { submissions.followed == stillRunning }
        assertEquals(entry.status, Outcome.ACCEPTED, entry.outcome())
    }

    private fun credentialQuestion(kind: String?, field: String?, site: String = "codechef"): JsonObject =
        JsonObject().apply {
            addProperty("event", "ask")
            if (kind != null) addProperty("kind", kind)
            if (field != null) addProperty("field", field)
            addProperty("site", site)
            addProperty("text", "Enter $field")
            addProperty("detail", "Use your <account> & password")
        }

    private fun credentialScript(vararg steps: Pair<JsonObject, Any?>, login: Boolean = false,
                                 pauseAfterLogin: File? = null): GeneralCommandLine {
        val fixture = Gson().toJson(steps.map { (question, answer) -> listOf(question, answer) })
        // The JVM uses the native charset for process arguments, which may be ASCII.
        val encodedFixture = Base64.getEncoder().encodeToString(fixture.toByteArray(Charsets.UTF_8))
        val script = """
            import base64, json, pathlib, sys, time
            fixture = json.loads(base64.b64decode(sys.argv[1]).decode('utf-8'))
            for index, (question, expected) in enumerate(fixture):
                print('##submitter ' + json.dumps(question), file=sys.stderr, flush=True)
                actual = json.loads(sys.stdin.readline())
                if type(actual) != type(expected) or actual != expected:
                    sys.exit('wrong reply to question ' + str(index + 1))
                if actual is None:
                    print('##submitter {"event":"error","reason":"no_answer","text":"No answer was given"}', file=sys.stderr)
                    sys.exit(1)
                if index == 0 and sys.argv[3]:
                    print('##submitter {"event":"progress","text":"Login received"}', file=sys.stderr, flush=True)
                    while not pathlib.Path(sys.argv[3]).exists():
                        time.sleep(0.02)
            if sys.argv[2] == 'false':
                print('##submitter {"event":"verdict","outcome":"accepted","text":"Accepted"}', file=sys.stderr)
        """.trimIndent()
        return GeneralCommandLine(Tools.python, "-X", "utf8", "-c", script, encodedFixture, login.toString(), pauseAfterLogin?.path ?: "")
    }

    fun testAnsweringTheSubmitter() {
        if (missing(test, Tools.noShell())) {
            return
        }
        val submissions = Submissions(project)
        submissions.sound = false
        val directory = com.intellij.openapi.util.io.FileUtil.createTempDirectory("chelper-submitter", null)
        try {
            val script = File(directory, "submitter.sh")
            script.writeText(standIn)
            // the stand-in that prints what an old submitter prints goes on to ask once this file is there
            val go = File(directory, "go")
            // The wait for a tool that wants a paste is the test's: the checks that would run when the
            // time is up are kept, and run when the test has seen what it is to see before them.
            val checks = java.util.concurrent.CopyOnWriteArrayList<Runnable>()
            submissions.afterPasteWait = { check -> checks.add(check) }
            // The stand-in run the way the plugin runs the submitter: with what the plugin passes, where it
            // runs it and in the environment it gives it. Being a script, it is run by the shell.
            fun run(task: String, play: String) {
                val line = net.egork.chelper.actions.SubmitAction.submitterCommandLine(directory.path, "sh",
                    "https://example.com/$play", "kotlin", File(directory, "Main.kt").path)
                line.parametersList.addAt(0, script.path)
                line.withEnvironment("CHELPER_TEST_GO", go.path)
                submissions.submit(task, "https://example.com/$play", line)
            }
            val asked = ArrayList<String>()
            submissions.answerer = { _, task, question ->
                asked.add("$task/${question.kind}/${question.text}/${question.detail}/${question.site}")
                when (question.kind) {
                    "secret" -> "pass \"word\""
                    "choice" -> question.options.indexOf("Anonymously").toString()
                    "paste" -> "[\n  {\"name\": \"a\",\n   \"value\": \"b\"}\n]\n"
                    else -> "egor"
                }
            }
            // asks all there is to ask, and takes each answer only as the line of JSON it is
            run("A. Asked", "login")
            until("the verdict comes") { submissions.submissions.single().outcome().isFinal }
            assertEquals(submissions.submissions.single().status, Outcome.ACCEPTED, submissions.submissions.single().outcome())
            assertEquals("all four as they are to be", submissions.submissions.single().status)
            // (each under the title of its dialog, which says what is being submitted)
            assertEquals(listOf("Submitting A. Asked/text/Login/Log in at example.com/toph", "Submitting A. Asked/secret/Password//",
                "Submitting A. Asked/choice/How//", "Submitting A. Asked/paste/Paste the JSON cookies array//"), asked)
            assertFalse("what was answered is not kept", submissions.submissions.single().log.contains("word"))

            // no answer: the tool is told null, and what it says of that is the status
            submissions.answerer = { _, _, _ -> null }
            run("B. Cancelled", "cancel")
            until("it fails") { submissions.submissions.first().outcome().isFinal }
            assertEquals(Outcome.FAILED, submissions.submissions.first().outcome())
            assertEquals("No answer was given", submissions.submissions.first().status)

            // run without what the plugin puts in its environment, it may not ask, and does not
            asked.clear()
            submissions.answerer = { _, _, question -> asked.add(question.kind); "egor" }
            submissions.submit("B. Not told", "", GeneralCommandLine("sh", script.path, "https://example.com/login"))
            until("it fails") { submissions.submissions.first().outcome().isFinal }
            assertEquals(Outcome.FAILED, submissions.submissions.first().outcome())
            assertEquals("it may not ask: SUBMITTER_EVENTS is not set", submissions.submissions.first().status)
            assertEquals(emptyList<String>(), asked)

            // One that prints what an old one prints and then asks, as a new one does, is not given up:
            // not when it has asked, and not while the answer is being thought about when the time an
            // old one is waited for is up.
            submissions.answerer = { _, _, question ->
                asked.add(question.kind)
                checks.forEach { it.run() }
                "[]"
            }
            run("B. Cookies", "cookies")
            until("it is seen to wait for a paste") { checks.size == 1 }
            go.writeText("")
            until("the verdict comes") { submissions.submissions.first().outcome().isFinal }
            assertEquals("asked and answered", submissions.submissions.first().status)
            assertEquals(Outcome.ACCEPTED, submissions.submissions.first().outcome())
            assertEquals(listOf("paste"), asked)
            assertEquals(1, checks.size)

            // a submitter that waits for cookies without asking the IDE is not waited for: not one that
            // ends the line it asks with, and not one that waits on that line
            for ((number, prompt) in listOf("echo 'Paste the JSON cookies array:'", "printf 'Paste the JSON cookies array: '").withIndex()) {
                submissions.submit("C. Old", "", GeneralCommandLine("sh", "-c", "$prompt; read cookies; echo never"))
                until("it is seen to wait for a paste") { checks.size == number + 2 }
                assertEquals(Outcome.PENDING, submissions.submissions.first().outcome())
                assertEquals(1, submissions.followed)
                checks.last().run()
                assertEquals(prompt, Outcome.FAILED, submissions.submissions.first().outcome())
                assertEquals(prompt, SubmitterOutput.NOT_LOGGED_IN, submissions.submissions.first().status)
                until("it is stopped") { submissions.followed == 0 }
            }

            // one that is not there
            submissions.submit("D. Missing", "", GeneralCommandLine("chelper-no-such-submitter", "x"))
            assertEquals(Outcome.FAILED, submissions.submissions.first().outcome())
            assertTrue(submissions.submissions.first().status, submissions.submissions.first().status.startsWith("Could not start chelper-no-such-submitter:") &&
                submissions.submissions.first().status.contains("submitterCommand in chelper.properties"))
        } finally {
            submissions.dispose()
            directory.deleteRecursively()
        }
        assertTrue(net.egork.chelper.submit.Web.submitterKnows("https://codeforces.com/contest/1/problem/A"))
        assertTrue(net.egork.chelper.submit.Web.submitterKnows("https://contest.yandex.com/contest/1/problems/A"))
        assertFalse(net.egork.chelper.submit.Web.submitterKnows("https://example.org/problem/1"))
    }

    /**
     * An address is an argument of the submitter, and a submitter may be run through a shell: nothing in
     * it is anything to one. The rule of the extension, webAddress of tasks.ts, with the cases of its test.
     */
    fun testAnAddressIsNothingToAShell() {
        val web = net.egork.chelper.submit.Web
        assertEquals("https://example.com/p?a=1%3Btouch%20x", web.address(" https://example.com/p?a=1;touch x "))
        assertEquals("https://example.com/p?a=%24%28id%29&b=%60id%60", web.address("https://example.com/p?a=\$(id)&b=`id`"))
        assertEquals("https://example.com/p?a=1%7Csh&b=%27x%27%22y%22", web.address("https://example.com/p?a=1|sh&b='x'\"y\""))
        assertEquals("https://example.com/a%7Bb%7Dc%21%2A%3C%3E%5E", web.address("https://example.com/a{b}c!*<>^"))
        assertEquals("https://example.com/%C3%A9?q=%D0%B6#%D1%8E", web.address("https://example.com/\u00e9?q=\u0436#\u044e"))
        for (address in listOf("https://codeforces.com/contest/1/problem/A", "https://atcoder.jp/contests/abc001/tasks/abc001_a",
            "https://contest.yandex.com/contest/1/problems/A/?a=1&b=2,3#x", "https://example.com/~me/a-b.c_d+e@f%20g:h")) {
            assertEquals(address, web.address(address))
        }
        val written = web.address("https://example.com/?q=;\$()`|'\"{}<>! *\t\\")!!
        assertTrue(written, written.matches(Regex("[A-Za-z0-9._~:/?#@%=+,&-]+")))
        for (none in listOf("ftp://x", "not one", "", "javascript:alert(1)", null)) {
            assertNull(none, web.address(none))
        }

        // an & of an address would end the command for the shell `wsl` runs its command line through: with
        // --exec it runs no shell, and without it the address is refused, with what to do said
        val plain = "https://codeforces.com/contest/1/problem/A"
        val query = "https://codeforces.com/problemset/problem?a=1&b=2"
        fun refusals(command: String) = listOf(query, plain).map { web.submitterRefusal(Submissions.command(command), it) != null }
        assertEquals(listOf(true, false), refusals("wsl submitter"))
        assertEquals(listOf(true, false), refusals("WSL.exe -d Ubuntu submitter"))
        assertEquals(listOf(true, false), refusals("\"C:\\Windows\\System32\\wsl.exe\" submitter"))
        assertEquals(listOf(true, false), refusals("/mnt/c/Windows/System32/wsl.exe submitter"))
        assertEquals(listOf(false, false), refusals("wsl --exec submitter"))
        assertEquals(listOf(false, false), refusals("wsl -d Ubuntu -e submitter"))
        assertEquals(listOf(false, false), refusals("wsl -d Ubuntu --exec submitter"))
        assertEquals(listOf(false, false), refusals("wsl --cd /tmp -e submitter"))
        assertEquals(listOf(false, false), refusals("wsl --system -u root --shell-type login --exec submitter"))
        // an -e after the options of wsl is an option of the command, which a shell runs
        assertEquals(listOf(true, false), refusals("wsl -- sh -e wrapper"))
        assertEquals(listOf(true, false), refusals("wsl sh -e wrapper"))
        assertEquals(listOf(true, false), refusals("wsl -d Ubuntu submitter --exec"))
        // and one that is the value of an option is no option
        assertEquals(listOf(true, false), refusals("wsl -d -e submitter"))
        assertEquals(listOf(false, false), refusals("submitter"))
        assertEquals(listOf(false, false), refusals("/opt/wsl-tools/submitter"))
        // the other ways to a shell
        assertEquals(listOf(true, false), refusals("ssh box submitter"))
        assertEquals(listOf(true, false), refusals("cmd /c submitter"))
        assertEquals(listOf(true, false), refusals("bash -lc submitter"))
        assertEquals(listOf(true, false), refusals("PowerShell.exe -File submit.ps1"))
        assertEquals(listOf(true, false), refusals("tools/submitter.CMD"))
        assertEquals(listOf(false, false), refusals(""))
        assertTrue(web.submitterRefusal(listOf("wsl", "submitter"), query)!!.contains("wsl --exec submitter"))
    }

    /** The settings are written next to their file and moved over it: nothing of that is left, and a link stays one. */
    fun testTheSettingsFileIsReplacedWhole() {
        val directory = java.nio.file.Files.createTempDirectory("chelper-settings")
        try {
            val file = directory.resolve("chelper.properties")
            net.egork.chelper.rust.RustSettings.replace(file, "first\n".toByteArray())
            net.egork.chelper.rust.RustSettings.replace(file, "second\n".toByteArray())
            assertEquals("second\n", java.nio.file.Files.readString(file))
            assertEquals(listOf("chelper.properties"), directory.toFile().list()!!.toList())
            // what the file has that is not understood stays when the settings are saved, and nothing else is made
            java.nio.file.Files.writeString(file, "# mine\nother=kept\n")
            net.egork.chelper.rust.RustSettings(language = net.egork.chelper.rust.Language.CPP).save(directory)
            val saved = java.nio.file.Files.readString(file)
            assertTrue(saved, saved.contains("other=kept") && saved.contains("language=cpp"))
            assertEquals(listOf("chelper.properties"), directory.toFile().list()!!.toList())
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    /**
     * A line that tells or asks something is read whole, however long it is and in however many pieces it
     * comes: a question that is dropped is waited on for ever. One that is longer than such a line can be
     * fails the submission.
     */
    fun testALongQuestionIsNotLost() {
        val output = SubmitterOutput()
        val detail = "d".repeat(20000)
        val line = "##submitter {\"event\":\"ask\",\"kind\":\"choice\",\"text\":\"Which\",\"detail\":\"$detail\"," +
            "\"options\":[\"${"o".repeat(5000)}\",\"second\"]}\n"
        output.standardError("some line\n" + line.substring(0, 10))
        line.substring(10).chunked(1000).forEach { output.standardError(it) }
        assertTrue(output.hasQuestion())
        val question = output.takeQuestion()!!
        assertEquals(detail, question.detail)
        assertEquals(listOf(5000, 6), question.options.map { it.length })
        assertEquals("Waiting for your answer", output.status)
        // any other line that long is not kept, and what follows it is read
        "y".repeat(100000).chunked(1000).forEach { output.standardError(it) }
        output.standardError("\n##submitter {\"event\":\"progress\",\"text\":\"Judging\"}\n")
        assertEquals("Judging", output.status)
        assertFalse(output.eventTooLong)
        // a message of more than 1 MiB is not waited for: in pieces, with no end in sight
        output.standardError("##submitter {\"event\":\"ask\",\"text\":\"")
        repeat(SubmitterOutput.EVENT_LIMIT / 4096 - 1) { output.standardError("z".repeat(4096)) }
        assertFalse(output.eventTooLong)
        assertTrue(output.standardError("z".repeat(8192)))
        assertTrue(output.eventTooLong && output.isOver && !output.hasQuestion())
        assertEquals(Outcome.FAILED, output.outcome)
        assertEquals(SubmitterOutput.EVENT_TOO_LONG, output.status)
        // or in one piece, ended
        val whole = SubmitterOutput()
        whole.standardError("##submitter {\"event\":\"progress\",\"text\":\"" + "z".repeat(SubmitterOutput.EVENT_LIMIT) + "\"}\n")
        assertTrue(whole.eventTooLong)
        assertEquals(SubmitterOutput.EVENT_TOO_LONG, whole.status)
    }

    /** What a judge says is shown by the dialogs as the text it is. */
    fun testWhatTheSubmitterSaysIsTextInADialog() {
        assertEquals("<html>Log in at &lt;b&gt;example.com&lt;/b&gt; &amp; wait<br><br>Login</html>",
            Submissions.literal("Log in at <b>example.com</b> & wait\r\n\nLogin"))
    }

    /**
     * A submitter that sends a message too long to be read is stopped, and an answer that is given once
     * the submitter is gone is said not to have been used.
     */
    fun testASubmitterThatIsStoppedOrGone() {
        if (missing(test, Tools.noShell())) {
            return
        }
        val submissions = Submissions(project)
        submissions.sound = false
        val said = java.util.concurrent.CopyOnWriteArrayList<String>()
        com.intellij.openapi.application.ApplicationManager.getApplication().messageBus.connect(testRootDisposable)
            .subscribe(com.intellij.notification.Notifications.TOPIC, object : com.intellij.notification.Notifications {
                override fun notify(notification: com.intellij.notification.Notification) {
                    said.add(notification.content)
                }
            })
        try {
            submissions.submit("E. Long", "", GeneralCommandLine("sh", "-c",
                "printf '##submitter ' >&2; head -c 1200000 /dev/zero | tr '\\0' x >&2; sleep 60; echo never"))
            until("it fails") { submissions.submissions.first().outcome().isFinal }
            assertEquals(Outcome.FAILED, submissions.submissions.first().outcome())
            assertEquals(SubmitterOutput.EVENT_TOO_LONG, submissions.submissions.first().status)
            until("it is stopped") { submissions.followed == 0 }

            // the tool asks and goes while the dialog is up: the answer that is typed then is not used, which is said
            var asked = 0
            submissions.answerer = { _, _, _ ->
                val deadline = System.currentTimeMillis() + 30000
                while (!submissions.submissions.first().outcome().isFinal && System.currentTimeMillis() < deadline) {
                    Thread.sleep(20)
                }
                asked++
                if (asked == 1) "egor" else null
            }
            for (round in 1..2) {
                submissions.submit("F. Gone $round", "", GeneralCommandLine("sh", "-c",
                    "echo '##submitter {\"event\":\"ask\",\"kind\":\"text\",\"text\":\"Login\"}' >&2; sleep 1; exit 3"))
                until("it is asked") { asked == round }
                assertEquals(Outcome.FAILED, submissions.submissions.first().outcome())
                if (round == 1) {
                    until("it is said") { said.contains(Submissions.ANSWER_NOT_USED) }
                } else {
                    // no answer is nothing to say anything of
                    Thread.sleep(300)
                    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
                    assertEquals(1, said.count { it == Submissions.ANSWER_NOT_USED })
                }
            }
        } finally {
            submissions.dispose()
        }
    }

    /**
     * Every wait for a paste has its time: what looked like the question and went on to be another line
     * does not use up the look at the question that comes after it, and the check that was made for it
     * does not give up the wait that began later.
     */
    fun testEveryWaitForAPasteIsLookedAt() {
        if (missing(test, Tools.noPython())) {
            return
        }
        val submissions = Submissions(project)
        submissions.sound = false
        val directory = com.intellij.openapi.util.io.FileUtil.createTempDirectory("chelper-submitter", null)
        try {
            val go = File(directory, "go")
            val script = File(directory, "submitter.py")
            script.writeText("""
                import os, sys, time
                sys.stdout.write("Paste the JSON cookies array: ")
                sys.stdout.flush()
                while not os.path.exists(sys.argv[1]):
                    time.sleep(0.05)
                print("is what an old tool would say")
                sys.stdout.write("Paste the JSON cookies array: ")
                sys.stdout.flush()
                sys.stdin.readline()
                print("never")
            """.trimIndent())
            val checks = java.util.concurrent.CopyOnWriteArrayList<Runnable>()
            submissions.afterPasteWait = { check -> checks.add(check) }
            submissions.submit("A. Twice", "", GeneralCommandLine(Tools.python, script.path, go.path))
            until("it is seen to wait for a paste") { checks.size == 1 }
            go.writeText("")
            until("it is seen to wait again") { checks.size == 2 }
            // the check of the wait that was none is not about the one that is
            checks[0].run()
            assertEquals(Outcome.PENDING, submissions.submissions.single().outcome())
            assertEquals(1, submissions.followed)
            checks[1].run()
            assertEquals(Outcome.FAILED, submissions.submissions.single().outcome())
            assertEquals(SubmitterOutput.NOT_LOGGED_IN, submissions.submissions.single().status)
            until("it is stopped") { submissions.followed == 0 }
            assertEquals(2, checks.size)
        } finally {
            submissions.dispose()
            directory.deleteRecursively()
        }
    }

    fun testSubmittersEndWithTheProject() {
        if (missing(test, Tools.noShell())) {
            return
        }
        // not the project's own instance: that one has to live on for the other tests
        val submissions = Submissions(project)
        submissions.sound = false
        val started = ArrayList<com.intellij.execution.process.OSProcessHandler>()
        submissions.started = { _, handler -> started.add(handler) }
        submissions.submit("A. Slow", "", GeneralCommandLine("sh", "-c", "exec sleep 60"))
        assertEquals(Outcome.PENDING, submissions.submissions.single().outcome())
        assertEquals(1, submissions.followed)
        submissions.dispose()
        assertEquals(0, submissions.followed)
        assertTrue("the submitter was stopped with the project", started.single().waitFor(15000))
        // and nothing is started for a project that is gone
        submissions.submit("B. Late", "", GeneralCommandLine("sh", "-c", "exit 0"))
        assertEquals(1, started.size)
        assertEquals(0, submissions.followed)
        assertEquals(1, submissions.submissions.size)
    }

    /**
     * A submission that is taken out of the history before its submitter is there to be stopped: nothing
     * is started for it, and what was started all the same is stopped and never followed.
     */
    fun testASubmissionRemovedBeforeItsSubmitterIsThere() {
        if (missing(test, Tools.noShell())) {
            return
        }
        val submissions = Submissions(project)
        submissions.sound = false
        try {
            var changes = 0
            submissions.addListener { changes++ }
            val started = ArrayList<com.intellij.execution.process.OSProcessHandler>()
            submissions.started = { _, handler -> started.add(handler) }
            // removed before the submitter is started
            submissions.added = { submissions.remove(it) }
            submissions.submit("A. Gone", "", GeneralCommandLine("sh", "-c", "exec sleep 60"))
            assertEquals(0, started.size)
            assertEquals(0, submissions.followed)
            assertTrue(submissions.submissions.isEmpty())
            // removed once it was started, before it could be found to be stopped
            submissions.added = null
            submissions.started = { submission, handler -> started.add(handler); submissions.remove(submission) }
            submissions.submit("B. Gone", "", GeneralCommandLine("sh", "-c", "exec sleep 60"))
            assertEquals(1, started.size)
            assertEquals(0, submissions.followed)
            assertTrue(submissions.submissions.isEmpty())
            assertTrue("the submitter that was started is stopped", started.single().waitFor(15000))
            assertTrue(changes > 0)
            // and one that is not removed is followed as ever
            submissions.started = null
            submissions.submit("C. Stays", "", GeneralCommandLine("sh", "-c", "echo Accepted"))
            until("the verdict comes") { submissions.submissions.single().outcome().isFinal }
            assertEquals(Outcome.ACCEPTED, submissions.submissions.single().outcome())
        } finally {
            submissions.dispose()
        }
    }

    fun testHistory() {
        val submissions = Submissions.of(project)
        submissions.sound = false
        var notified = 0
        submissions.addListener { notified++ }
        val shell = !missing("$test: following a submitter that runs", Tools.noShell())
        if (shell) {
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
        assertTrue(failed.status, failed.status.startsWith("Could not start /no/such/submitter-binary:"))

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

        if (shell) {
            // stopping a submission takes it away without a verdict
            var stopped: com.intellij.execution.process.OSProcessHandler? = null
            submissions.started = { _, handler -> stopped = handler }
            submissions.submit("E. Slow", "", GeneralCommandLine("sh", "-c", "exec sleep 60"))
            submissions.started = null
            val slow = submissions.submissions[0]
            assertEquals(Outcome.PENDING, slow.outcome())
            assertEquals(1, submissions.followed)
            submissions.remove(slow)
            assertFalse(submissions.submissions.contains(slow))
            assertEquals(0, submissions.followed)
            assertTrue("its submitter is stopped", stopped!!.waitFor(15000))
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            assertEquals("a stopped submission stays as it was", Outcome.PENDING, slow.outcome())
        }
        // the history has a limit: seen with a submitter that cannot be started, so that nothing is run for it
        repeat(205) { submissions.submit("F$it", "", GeneralCommandLine("/no/such/submitter-binary")) }
        assertEquals(200, submissions.submissions.size)
        assertEquals("F204", submissions.submissions[0].task)
        assertEquals("F5", submissions.submissions[199].task)
        assertTrue(submissions.submissions.all { it.outcome() == Outcome.FAILED })
        assertEquals(0, submissions.followed)
        submissions.clearFinished()
        assertTrue(submissions.submissions.isEmpty())
    }

    /** The submitter is named in full where Windows would find it: the first directory of the path that has it. */
    fun testProgramInPath() {
        val first = java.nio.file.Files.createTempDirectory("chelper-path-a")
        val second = java.nio.file.Files.createTempDirectory("chelper-path-b")
        try {
            java.nio.file.Files.writeString(second.resolve("submitter.EXE"), "")
            java.nio.file.Files.writeString(second.resolve("tool.sh"), "")
            val path = listOf(first, second).joinToString(java.io.File.pathSeparator)
            assertEquals(second.resolve("submitter.EXE").toString(), Submissions.inPath("submitter", path, ".COM;.EXE"))
            assertEquals(second.resolve("tool.sh").toString(), Submissions.inPath("tool.sh", path, ".COM;.EXE"))
            assertNull(Submissions.inPath("absent", path, ".COM;.EXE"))
            assertNull(Submissions.inPath("submitter", null, null))
        } finally {
            first.toFile().deleteRecursively()
            second.toFile().deleteRecursively()
        }
    }
}
