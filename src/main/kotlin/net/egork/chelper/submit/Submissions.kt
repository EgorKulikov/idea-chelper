package net.egork.chelper.submit

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.wm.ToolWindowManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.LineEvent
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** One submission, as shown in the Submissions tool window. */
class Submission {
    var task: String = ""
    var problemUrl: String = ""
    var time: Long = 0
    var outcome: String = Outcome.PENDING.name
    var status: String = ""
    var submissionUrl: String? = null
    var log: String = ""

    /** Whether this is no submission but a login to a judge, see [Submissions.login]. */
    var login: Boolean = false

    fun outcome(): Outcome = try {
        Outcome.valueOf(outcome)
    } catch (e: IllegalArgumentException) {
        Outcome.UNKNOWN
    }
}

/**
 * The submissions made from the project, newest first: runs the submitter tool, follows it, and keeps
 * the history between IDE sessions.
 */
@Service(Service.Level.PROJECT)
@State(name = "CHelperSubmissions", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class Submissions(private val project: Project) : PersistentStateComponent<Submissions.Saved>, Disposable {
    class Saved {
        var sound: Boolean = true
        var submissions: MutableList<Submission> = ArrayList()
    }

    /** A submitter that is still running. */
    private class Running(val handler: OSProcessHandler, login: Boolean, val credentialJudge: Judge?) {
        val output = SubmitterOutput(login)

        /** The password entered with a login, held under [lock] until the very next question. */
        var password: PendingPassword? = null

        fun clearPassword() {
            password?.value?.fill('\u0000')
            password = null
        }

        fun takePassword(question: SubmitterOutput.Question): String? {
            val pending = password ?: return null
            return try {
                if (question.ordinal == pending.ordinal && question.isPassword && question.site == credentialJudge?.name) {
                    pending.value.concatToString()
                } else null
            } finally {
                clearPassword()
            }
        }

        /**
         * The number of the wait for a paste that was noticed last, see [SubmitterOutput.pasteWaits]: every
         * wait is looked at once, and a check is about the wait it was made for.
         */
        var pasteWait = 0

        /** Claimed by whoever announces the verdict, so that it is announced once. */
        val announced = AtomicBoolean()
    }

    private class PendingPassword(val ordinal: Long, val value: CharArray)

    /** Guards the history and the fields of the submissions in it. */
    private val lock = Any()
    private var saved = Saved()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val running = ConcurrentHashMap<Submission, Running>()

    @Volatile
    private var disposed = false

    /** How many submitters are being followed. */
    internal val followed: Int
        get() = synchronized(lock) { running.size }

    /** For tests: called once a submission is in the history, before its submitter is started. */
    internal var added: ((Submission) -> Unit)? = null

    /** For tests: called once the submitter of a submission is started, before it is followed. */
    internal var started: ((Submission, OSProcessHandler) -> Unit)? = null

    /**
     * Has a check run once a tool that waits for a paste was given the time to ask for it through the IDE
     * instead, see [PASTE_WAIT]. A field, for tests to do the waiting themselves.
     */
    internal var afterPasteWait: (Runnable) -> Unit = { check ->
        com.intellij.util.concurrency.AppExecutorUtil.getAppScheduledExecutorService()
            .schedule(check, PASTE_WAIT, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /** Whether the submission is in the history. For a caller that holds the lock. */
    private fun listed(submission: Submission): Boolean = saved.submissions.any { it === submission }

    /**
     * Stops a submitter that was started and is not followed: one whose submission went before it was
     * there to be stopped. A handler stops its process only once it was told to start.
     */
    private fun stop(handler: OSProcessHandler) {
        handler.destroyProcess()
        handler.startNotify()
    }

    var sound: Boolean
        get() = synchronized(lock) { saved.sound }
        set(value) = synchronized(lock) { saved.sound = value }

    /** Newest first. */
    val submissions: List<Submission>
        get() = synchronized(lock) { ArrayList(saved.submissions) }

    /** A copy: what is saved must not change under the hands of whoever writes it out. */
    override fun getState(): Saved = synchronized(lock) {
        val copy = Saved()
        copy.sound = saved.sound
        for (submission in saved.submissions) {
            val entry = Submission()
            entry.task = submission.task
            entry.problemUrl = submission.problemUrl
            entry.time = submission.time
            entry.outcome = submission.outcome
            entry.login = submission.login
            if (submission.login) {
                // What a login said is shown while the IDE runs and is not kept: a judge that refuses one
                // may say more than belongs in a file of the project, and one that takes it says who it is
                entry.status = keptLoginStatus(submission.outcome())
            } else {
                entry.status = submission.status
                entry.submissionUrl = submission.submissionUrl
                entry.log = submission.log
            }
            copy.submissions.add(entry)
        }
        copy
    }

    override fun loadState(state: Saved) {
        // whatever was being judged when the IDE closed is no longer followed
        for (submission in state.submissions) {
            if (submission.outcome() == Outcome.PENDING) {
                submission.outcome = Outcome.UNKNOWN.name
                submission.status = "Not followed to the end: " + submission.status
            }
        }
        synchronized(lock) {
            saved = state
        }
    }

    /** The project is closing: the submitters still running go with it. */
    override fun dispose() {
        val entries = synchronized(lock) {
            disposed = true
            val all = ArrayList(running.values)
            all.forEach { it.clearPassword() }
            running.clear()
            all
        }
        for (entry in entries) {
            entry.handler.destroyProcess()
        }
        listeners.clear()
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun changed() {
        for (listener in listeners) {
            listener()
        }
    }

    fun clearFinished() {
        synchronized(lock) {
            saved.submissions.removeIf { it.outcome().isFinal }
        }
        changed()
    }

    /** Takes the submission out of the history; if it is still being followed, that stops, silently. */
    fun remove(submission: Submission) {
        val entry = synchronized(lock) {
            saved.submissions.remove(submission)
            running.remove(submission)?.also { it.clearPassword() }
        }
        entry?.handler?.destroyProcess()
        changed()
    }

    /**
     * Runs the submitter with the given command line (the SUBMITTER_EVENTS variable should be set in it)
     * and shows the submission in the tool window.
     */
    fun submit(task: String, problemUrl: String, commandLine: GeneralCommandLine) = start(task, problemUrl, commandLine)

    /**
     * Logs in to a judge ahead of the submissions: runs `submitter login <judge>` with the given command
     * line and shows it among the submissions, where it asks what it has to as a submission does. It has
     * no verdict: it is done when the submitter ends, and has worked if that ended well.
     */
    fun login(judge: Judge, commandLine: GeneralCommandLine) = start(loginTitle(judge), judge.address, commandLine, judge)

    private fun start(task: String, problemUrl: String, commandLine: GeneralCommandLine, loginJudge: Judge? = null) {
        val login = loginJudge != null
        val submission = Submission()
        submission.task = task
        submission.problemUrl = problemUrl
        submission.time = System.currentTimeMillis()
        submission.status = if (login) "Logging in" else "Submitting"
        submission.login = login
        val dropped = ArrayList<Running>()
        synchronized(lock) {
            // a build that finishes after the project was closed submits nothing
            if (disposed) {
                return
            }
            saved.submissions.add(0, submission)
            while (saved.submissions.size > LIMIT) {
                running.remove(saved.submissions.removeAt(saved.submissions.size - 1))?.let {
                    it.clearPassword()
                    dropped.add(it)
                }
            }
        }
        for (old in dropped) {
            old.handler.destroyProcess()
        }
        added?.invoke(submission)
        try {
            // Between here and the moment its submitter is there to be stopped, a submission can be taken
            // out of the history, by the user or by the limit, and the project can close. Then nothing is
            // started; what was started all the same is stopped, and is never followed.
            if (synchronized(lock) { disposed || !listed(submission) }) {
                changed()
                return
            }
            val credentialJudge = (loginJudge ?: Judge.of(problemUrl))?.takeIf { it.name in PASSWORD_JUDGES }
            val entry = Running(OSProcessHandler(commandLine), login, credentialJudge)
            started?.invoke(submission, entry.handler)
            val late = synchronized(lock) {
                val gone = disposed || !listed(submission)
                if (!gone) {
                    running[submission] = entry
                }
                gone
            }
            if (late) {
                stop(entry.handler)
                changed()
                return
            }
            entry.handler.addProcessListener(object : ProcessListener {
                override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                    follow(submission, entry) { output ->
                        when (outputType) {
                            ProcessOutputTypes.STDERR -> output.standardError(event.text)
                            ProcessOutputTypes.STDOUT -> output.standardOutput(event.text)
                            else -> false
                        }
                    }
                }

                override fun processTerminated(event: ProcessEvent) {
                    follow(submission, entry) { output ->
                        output.finished(event.exitCode)
                        true
                    }
                    synchronized(lock) {
                        running.remove(submission, entry)
                    }
                }
            })
            entry.handler.startNotify()
        } catch (e: Exception) {
            val shown = synchronized(lock) {
                submission.outcome = Outcome.FAILED.name
                submission.status = "Could not start ${commandLine.exePath}: ${e.message}. Install submitter from " +
                    "https://github.com/EgorKulikov/submitter where the IDE finds it on its PATH (on Windows that " +
                    "is the Windows one, also for a project inside WSL), or give its command as submitterCommand " +
                    "in chelper.properties"
                !disposed && listed(submission)
            }
            // a failure of a submission that is not shown any more is nobody's news
            if (shown) {
                judged(Outcome.FAILED)
            }
        }
        changed()
        ApplicationManager.getApplication().invokeLater({
            ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW)?.show()
        }, project.disposed)
    }

    /**
     * Applies a piece of news from the submitter. Standard output and standard error arrive on different
     * threads: reading the news, copying it to the submission and deciding who announces the verdict
     * happen under one lock; listeners and the sound come after it.
     */
    private fun follow(submission: Submission, entry: Running, news: (SubmitterOutput) -> Boolean) {
        var announce: Outcome? = null
        var stale = false
        var wait = 0
        var stop = false
        synchronized(lock) {
            // stopped by the user, or the project is gone: nothing to show and nothing to announce
            if (disposed || running[submission] !== entry) {
                return
            }
            val output = entry.output
            val before = output.eventTooLong
            val told = news(output)
            if (output.isOver || output.outcome.isFinal) {
                entry.clearPassword()
            }
            // a message that is too long to be read: the tool is not followed further, and is stopped
            stop = output.eventTooLong && !before
            // every time the tool starts to wait, not the first only: what looked like a wait and was
            // taken back says nothing of the wait that comes after it. Looked at whatever the news were:
            // a wait that is taken back is no news of its own.
            stale = output.waitsForPaste && output.pasteWaits != entry.pasteWait
            entry.pasteWait = output.pasteWaits
            wait = entry.pasteWait
            if (!told && !stale) {
                return
            }
            submission.status = output.status
            submission.submissionUrl = output.submissionUrl
            submission.log = output.log.toString()
            submission.outcome = output.outcome.name
            if (output.outcome.isFinal && entry.announced.compareAndSet(false, true) &&
                // a login that worked is no verdict, and does not sound like one
                !(output.isLogin && output.outcome == Outcome.ACCEPTED)) {
                announce = output.outcome
            }
        }
        changed()
        announce?.let { judged(it) }
        if (stop) {
            entry.handler.destroyProcess()
        }
        if (stale) {
            // a submitter that asks through the IDE says so right away; one that does not would wait for ever
            afterPasteWait(Runnable {
                // looked at and given up in one step under the lock: a question that arrives is either
                // before it, and the tool is not given up, or after it, and is no question any more
                var given = false
                follow(submission, entry) { output ->
                    // the wait this check was made for: one that began later has its own time, and its own check
                    given = entry.pasteWait == wait && output.giveUpWaitingForPaste()
                    given
                }
                if (given) {
                    entry.handler.destroyProcess()
                }
            })
        }
        answer(submission, entry)
    }

    /** Asks the user what the submitter has asked, if it has, and gives it the answer. */
    private fun answer(submission: Submission, entry: Running) {
        if (synchronized(lock) { running[submission] !== entry || !entry.output.hasQuestion() }) {
            return
        }
        ApplicationManager.getApplication().invokeLater({
            // taken here, a moment later: what the tool printed before asking has arrived by now
            val (question, password) = synchronized(lock) {
                if (running[submission] !== entry) return@invokeLater
                val asked = entry.output.takeQuestion() ?: return@invokeLater
                asked to entry.takePassword(asked)
            }
            val reply = password ?: ask(submission, entry, question)
            // an answer that cannot be one is no answer: the tool says what it makes of that
            val line = question.line(reply) ?: "null"
            ApplicationManager.getApplication().executeOnPooledThread {
                // The tool may have gone while the dialog was up: then there is nobody to answer. The
                // status goes back to "Submitting" before the answer is written, not after: what the tool
                // asks next, having read it, is a new wait.
                var there = false
                follow(submission, entry) { output ->
                    there = !output.isOver && (password == null || output.questionsAsked == question.ordinal)
                    there && output.answered()
                }
                if (there) {
                    try {
                        val input = entry.handler.processInput
                        input.write((line + "\n").toByteArray(Charsets.UTF_8))
                        input.flush()
                    } catch (ignored: java.io.IOException) {
                        // the tool has gone
                        synchronized(lock) {
                            if (entry.password?.ordinal == question.ordinal + 1) entry.clearPassword()
                        }
                    }
                } else if (reply != null) {
                    // an answer that was given to a dialog nobody waited behind is not dropped silently
                    net.egork.chelper.util.Messenger.publishMessage(ANSWER_NOT_USED, com.intellij.notification.NotificationType.WARNING)
                }
            }
        }, project.disposed)
    }

    private fun ask(submission: Submission, entry: Running, question: SubmitterOutput.Question): String? {
        // The tool may go while a dialog is up. Check again before keeping any password for it.
        fun waiting() = synchronized(lock) { !disposed && running[submission] === entry && !entry.output.isOver }
        val judge = entry.credentialJudge
        if (judge != null && question.isLogin && question.site == judge.name) {
            if (!waiting()) return null
            val custom = credentialAnswerer
            val credentials = (if (custom != null) custom(project, judge, question)
                else LoginCredentialsDialog(project, judge, question, if (submission.login) null else doing(submission)).ask())
                ?: return null
            synchronized(lock) {
                if (waiting() && !entry.output.outcome.isFinal && entry.output.questionsAsked == question.ordinal) {
                    entry.password = PendingPassword(question.ordinal + 1, credentials.password)
                } else {
                    credentials.password.fill('\u0000')
                }
            }
            return credentials.login
        }
        val custom = answerer
        return if (custom != null) custom(project, doing(submission), question) else
            ask(project, doing(submission), question, ::waiting)
    }

    /** For tests: answers in the place of the dialogs, given the title of the dialog and the question. */
    internal var answerer: ((Project, String, SubmitterOutput.Question) -> String?)? = null

    /** For tests: answers in the place of the combined login form. */
    internal var credentialAnswerer: ((Project, Judge, SubmitterOutput.Question) -> LoginCredentials?)? = null

    /** For tests: called with every outcome that is announced, whether it sounds or not. */
    internal var announced: ((Outcome) -> Unit)? = null

    private fun judged(outcome: Outcome) {
        announced?.invoke(outcome)
        if (sound) {
            play(outcome)
        }
    }

    companion object {
        const val TOOL_WINDOW = "Submissions"

        /** The variable that tells the submitter what it may say and ask on its standard error, and its value. */
        const val EVENTS_VARIABLE = "SUBMITTER_EVENTS"
        const val EVENTS = "ask"

        /** The submitter asks these judges' login and password questions back to back. */
        private val PASSWORD_JUDGES = setOf("codechef", "toph", "uoj", "ucup", "yosupo")

        /** What the user is told of an answer that was given once the submitter was gone. */
        const val ANSWER_NOT_USED = "the submitter had ended: the answer was not used"

        /**
         * A text of the submitter as a dialog shows it: the dialogs take a message for HTML, one that starts
         * as HTML does or any, and what a judge says is text. It is given as HTML that shows the text as it is.
         */
        internal fun literal(text: String): String =
            "<html>" + com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(text).replace("\r", "").replace("\n", "<br>") + "</html>"

        /** How long a tool that waits for a paste is given to ask for it through the IDE instead, ms. */
        private const val PASTE_WAIT = 2000L

        /**
         * Asks for a paste until what is pasted is one, or nothing is. A paste that is none is asked for
         * again only while the tool still waits for it: one that has gone meanwhile is asked nothing more.
         *
         * @param dialog shows the text and returns what was pasted, null if nothing was
         * @return the paste, or null for no answer
         */
        internal fun askForPaste(message: String, question: SubmitterOutput.Question, waiting: () -> Boolean,
                                 dialog: (String) -> String?): String? {
            var text = message
            while (waiting()) {
                val pasted = dialog(text) ?: return null
                if (question.line(pasted) != null) {
                    return pasted
                }
                text = "$message\n\nThat was not a JSON array: copy all of what the extension exports."
            }
            return null
        }

        /**
         * The dialog for a question of the submitter; null if the user gave no answer.
         *
         * @param doing what the tool was started for, the title of the dialog
         * @param waiting whether the tool still waits for the answer
         */
        private fun ask(project: Project, doing: String, question: SubmitterOutput.Question, waiting: () -> Boolean): String? {
            val title = if (question.site.isEmpty()) doing else "$doing: ${question.site}"
            val text = listOf(question.detail, question.text).filter { it.isNotBlank() }.joinToString("\n\n")
            val message = literal(text)
            return when (question.kind) {
                "secret" -> com.intellij.openapi.ui.Messages.showPasswordDialog(project, message, title, null)
                "choice" -> {
                    val options = question.options.toTypedArray()
                    if (options.isEmpty()) {
                        return null
                    }
                    val chosen = com.intellij.openapi.ui.Messages.showChooseDialog(project, message, title, null, options, options[0])
                    if (chosen < 0) null else chosen.toString()
                }
                "paste" -> askForPaste(text, question, waiting) { shown ->
                    com.intellij.openapi.ui.Messages.showMultilineInputDialog(project, literal(shown), title, null, null, null)
                }
                else -> com.intellij.openapi.ui.Messages.showInputDialog(project, message, title, null)
            }
        }
        private const val LIMIT = 200

        /** What the tool of a card was started for, the title of what it asks. */
        internal fun doing(submission: Submission): String =
            if (submission.login) submission.task else "Submitting ${submission.task}"

        /**
         * What the submitter is told through its environment: that what it has to ask it can ask the IDE.
         * A submitter that is run inside WSL from Windows (`wsl --exec submitter`) gets no variable of
         * Windows unless WSLENV names it, so it is named there.
         *
         * @param command the words of the submitter, see [command]
         * @param inherited the WSLENV the IDE has itself
         */
        @JvmStatic
        @JvmOverloads
        fun environment(command: List<String>, inherited: String? = System.getenv("WSLENV")): Map<String, String> {
            val asks = mutableMapOf(EVENTS_VARIABLE to EVENTS)
            val program = command.firstOrNull()?.substringAfterLast('/')?.substringAfterLast('\\')?.lowercase()?.removeSuffix(".exe")
            if (program == "wsl") {
                val named = (inherited ?: "").split(':').filter { it.isNotBlank() && it.substringBefore('/') != EVENTS_VARIABLE }
                asks["WSLENV"] = (named + "$EVENTS_VARIABLE/u").joinToString(":")
            }
            return asks
        }

        /**
         * Whether the submitter of the project may be started, and what is said if it may not: it is a
         * program the settings of the project name, and it is given passwords and the solution, so not for
         * a project that was opened without being trusted.
         *
         * @param what what was asked for, as the message names it: "Nothing was submitted"
         */
        @JvmStatic
        fun mayStart(project: Project, what: String): Boolean {
            if (com.intellij.ide.trustedProjects.TrustedProjects.isProjectTrusted(project)) {
                return true
            }
            net.egork.chelper.util.Messenger.publishMessage("$what: the project is not trusted, and its settings say " +
                "what program the submitter is", com.intellij.notification.NotificationType.WARNING)
            return false
        }

        /** The file the submitter keeps its sessions in, in the directory it is started in. */
        const val SESSIONS = ".submitter_cookies.json"

        /**
         * Whether git would take the sessions of the submitter with the rest of that directory: it is a
         * repository, and the file is not ignored there. Asks git, so not for the UI thread; false where
         * that cannot be told.
         */
        @JvmStatic
        fun sessionsAreTracked(directory: String?): Boolean = try {
            val asked = GeneralCommandLine("git", "check-ignore", "-q", SESSIONS).withWorkDirectory(directory ?: return false)
            // 0 is ignored, 1 is not, anything else is no repository or no git
            com.intellij.execution.util.ExecUtil.execAndGetOutput(asked, 10000).exitCode == 1
        } catch (e: Exception) {
            false
        }

        /** What is kept of a login with the history of the project: how it ended, in words of the plugin. */
        internal fun keptLoginStatus(outcome: Outcome): String = when (outcome) {
            Outcome.ACCEPTED -> SubmitterOutput.LOGGED_IN
            Outcome.PARTIAL -> "Logged in, with a warning"
            Outcome.PENDING -> "Logging in"
            else -> "Login failed"
        }

        /** What a login to a judge is called among the submissions. */
        fun loginTitle(judge: Judge): String = "Log in to ${judge.title}"

        /** `<submitter> login <judge>`, the words of a login after those of the submitter. */
        @JvmStatic
        fun loginCommand(submitterCommand: String, judge: Judge): List<String> = command(submitterCommand) + listOf("login", judge.name)

        /**
         * The command with its program named in full, on Windows: the platform runs a command line inside
         * WSL when its directory is there and the program is only a name, and the submitter has to run on
         * the machine of the IDE, where the browser is. A program that is not found stays as it is named.
         */
        fun onThisMachine(command: List<String>): List<String> {
            val program = command.firstOrNull() ?: return command
            if (!com.intellij.openapi.util.SystemInfo.isWindows || program.contains('/') || program.contains('\\')) {
                return command
            }
            return listOf(inPath(program, System.getenv("PATH"), System.getenv("PATHEXT")) ?: program) + command.drop(1)
        }

        /** Where Windows finds a program of that name: the directories of the path, the extensions it adds. */
        fun inPath(program: String, path: String?, extensions: String?): String? {
            val endings = if (program.contains('.')) listOf("") else
                (extensions ?: ".COM;.EXE;.BAT;.CMD").split(';').filter { it.isNotBlank() }
            for (directory in (path ?: "").split(java.io.File.pathSeparatorChar).filter { it.isNotBlank() }) {
                for (ending in endings) {
                    val file = java.io.File(directory.trim().trim('"'), program + ending)
                    if (file.isFile) {
                        return file.absolutePath
                    }
                }
            }
            return null
        }

        /**
         * The submitterCommand of the settings as the words of a command: it is a command line, split
         * the way the arguments for the build are, so that quotes keep a word together. What a submission
         * is told follows them. One word, as it used to be, is that word.
         */
        @JvmStatic
        fun command(submitterCommand: String): List<String> =
            com.intellij.util.execution.ParametersListUtil.parse(submitterCommand).ifEmpty { listOf(submitterCommand) }

        fun of(project: Project): Submissions = project.getService(Submissions::class.java)

        /**
         * A short chime: rising for an accepted submission, falling for a rejected one, a single note
         * for anything in between. Synthesised, so there is nothing to ship or to go missing.
         */
        fun play(outcome: Outcome) {
            val notes = when (outcome) {
                Outcome.ACCEPTED -> doubleArrayOf(659.25, 880.0, 1318.5)
                Outcome.REJECTED, Outcome.FAILED -> doubleArrayOf(392.0, 277.18)
                else -> doubleArrayOf(587.33, 587.33)
            }
            Thread({
                try {
                    val rate = 44100
                    val noteLength = rate * 16 / 100
                    val samples = ByteArray(notes.size * noteLength * 2)
                    for ((n, frequency) in notes.withIndex()) {
                        for (i in 0 until noteLength) {
                            val t = i.toDouble() / rate
                            val envelope = minOf(1.0, i / 200.0) * exp(-t * 14)
                            val value = (sin(2 * PI * frequency * t) + 0.3 * sin(4 * PI * frequency * t)) * envelope
                            val sample = (value * 9000).toInt()
                            val at = (n * noteLength + i) * 2
                            samples[at] = sample.toByte()
                            samples[at + 1] = (sample shr 8).toByte()
                        }
                    }
                    val format = AudioFormat(rate.toFloat(), 16, 1, true, false)
                    val clip = AudioSystem.getClip()
                    clip.addLineListener { event ->
                        if (event.type == LineEvent.Type.STOP) {
                            clip.close()
                        }
                    }
                    clip.open(format, samples, 0, samples.size)
                    clip.start()
                } catch (ignored: Throwable) {
                    // no audio device; the window shows the verdict anyway
                }
            }, "CHelper verdict sound").apply { isDaemon = true }.start()
        }
    }
}
