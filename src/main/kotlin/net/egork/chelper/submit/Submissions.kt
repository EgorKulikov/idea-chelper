package net.egork.chelper.submit

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputTypes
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
class Submissions(private val project: Project) : PersistentStateComponent<Submissions.Saved> {
    class Saved {
        var sound: Boolean = true
        var submissions: MutableList<Submission> = ArrayList()
    }

    private var saved = Saved()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val running = ConcurrentHashMap<Submission, OSProcessHandler>()

    var sound: Boolean
        get() = saved.sound
        set(value) {
            saved.sound = value
        }

    /** Newest first. */
    val submissions: List<Submission>
        get() = synchronized(saved) { ArrayList(saved.submissions) }

    override fun getState(): Saved = synchronized(saved) {
        val copy = Saved()
        copy.sound = saved.sound
        copy.submissions = ArrayList(saved.submissions)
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
        saved = state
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
        synchronized(saved) {
            saved.submissions.removeIf { it.outcome().isFinal }
        }
        changed()
    }

    fun remove(submission: Submission) {
        running.remove(submission)?.destroyProcess()
        synchronized(saved) {
            saved.submissions.remove(submission)
        }
        changed()
    }

    /**
     * Runs the submitter with the given command line (the SUBMITTER_EVENTS variable should be set in it)
     * and shows the submission in the tool window.
     */
    fun submit(task: String, problemUrl: String, commandLine: GeneralCommandLine) {
        val submission = Submission()
        submission.task = task
        submission.problemUrl = problemUrl
        submission.time = System.currentTimeMillis()
        submission.status = "Submitting"
        synchronized(saved) {
            saved.submissions.add(0, submission)
            while (saved.submissions.size > LIMIT) {
                saved.submissions.removeAt(saved.submissions.size - 1)
            }
        }
        val output = SubmitterOutput()
        fun publish() {
            submission.status = output.status
            submission.submissionUrl = output.submissionUrl
            submission.log = output.log.toString().takeLast(LOG_LIMIT)
            submission.outcome = output.outcome.name
            changed()
        }
        try {
            val handler = OSProcessHandler(commandLine)
            running[submission] = handler
            handler.addProcessListener(object : ProcessListener {
                override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                    val changed = synchronized(output) {
                        when (outputType) {
                            ProcessOutputTypes.STDERR -> output.standardError(event.text)
                            ProcessOutputTypes.STDOUT -> output.standardOutput(event.text)
                            else -> false
                        }
                    }
                    if (changed) {
                        val judged = synchronized(output) { output.outcome.isFinal }
                        val wasJudged = submission.outcome().isFinal
                        publish()
                        if (judged && !wasJudged) {
                            judged(submission)
                        }
                    }
                }

                override fun processTerminated(event: ProcessEvent) {
                    val wasJudged = submission.outcome().isFinal
                    synchronized(output) { output.finished(event.exitCode) }
                    running.remove(submission)
                    publish()
                    if (!wasJudged) {
                        judged(submission)
                    }
                }
            })
            handler.startNotify()
        } catch (e: Exception) {
            output.failed("Could not start submitter: ${e.message}. Install it from " +
                "https://github.com/EgorKulikov/submitter")
            publish()
            judged(submission)
        }
        changed()
        ApplicationManager.getApplication().invokeLater({
            ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW)?.show()
        }, project.disposed)
    }

    private fun judged(submission: Submission) {
        if (sound) {
            play(submission.outcome())
        }
    }

    companion object {
        const val TOOL_WINDOW = "Submissions"
        private const val LIMIT = 200
        private const val LOG_LIMIT = 8000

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
