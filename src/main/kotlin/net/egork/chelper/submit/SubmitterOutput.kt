package net.egork.chelper.submit

import com.google.gson.JsonParser

enum class Outcome {
    /** Not judged yet. */
    PENDING,
    ACCEPTED,
    PARTIAL,
    REJECTED,

    /** The submission did not go through, or its verdict could not be read. */
    FAILED,

    /** Judged, but what the verdict means could not be told. */
    UNKNOWN;

    val isFinal: Boolean
        get() = this != PENDING
}

/**
 * Follows a run of the submitter tool. A submitter that knows SUBMITTER_EVENTS reports the address of the
 * submission, the progress and the verdict as "##submitter {json}" lines on standard error, and those are
 * what counts. For one that does not, the same is read off what it shows to a person: a status line
 * redrawn in place and a final line, coloured when the output has colours.
 */
class SubmitterOutput(
    /** Whether the tool was started to log in to a judge and not to submit: it ends without a verdict then. */
    private val login: Boolean = false
) {
    val isLogin: Boolean get() = login

    /** What is said of a tool that wants what it cannot ask for here. */
    private fun notLoggedIn(): String = if (login) LOGIN_NOT_ASKED else NOT_LOGGED_IN

    /** What is shown until the tool says more. */
    private val starting = if (login) "Logging in" else "Submitting"

    /** What the tool printed, as a person would see it at the end: redrawn status lines collapsed. */
    val log = StringBuilder()
    var submissionUrl: String? = null
        private set
    var status: String = starting
        private set
    var outcome: Outcome = Outcome.PENDING
        private set

    /**
     * Something the tool asks of the user, see the `ask` event: a line of text, one that is not shown, one
     * of the options, or JSON to paste. [detail] is what the user has to know to answer, [site] the judge
     * as the tool calls it, and [field] the value it asks for.
     */
    class Question(declaredKind: String?, val text: String, val options: List<String>, val detail: String, val site: String,
                   val field: String? = null, internal val ordinal: Long = 0) {
        val kind = declaredKind ?: "text"
        internal val isLogin = declaredKind == "text" && field == "login"
        internal val isPassword = declaredKind == "secret" && field == "password"

        /**
         * The line that answers the question: one JSON value, a string, the number of an option, the pasted
         * array; null for no answer. @return null if what was given cannot be the answer
         */
        fun line(answer: String?): String? {
            if (answer == null) {
                return "null"
            }
            return when (kind) {
                "choice" -> answer.trim().toIntOrNull()?.takeIf { it in options.indices }?.toString()
                "paste" -> try {
                    JsonParser.parseString(answer).takeIf { it.isJsonArray }?.toString()
                } catch (e: Exception) {
                    null
                }
                else -> if (answer.isBlank()) null else com.google.gson.JsonPrimitive(answer).toString()
            }
        }
    }

    private var question: Question? = null
    internal var questionsAsked = 0L
        private set

    /** Whether the tool has asked for cookies the way one that cannot ask a tool does: it then waits for ever. */
    var waitsForPaste = false
        private set(value) {
            if (value && !field) {
                pasteWaits++
            }
            field = value
        }

    /**
     * How many times the tool has started to wait for a paste, see [waitsForPaste]: what looked like the
     * question and went on to be another line is taken back, and the question may follow it, in one piece
     * of output even.
     */
    var pasteWaits = 0
        private set

    /** Whether [waitsForPaste] is set by a line that is not ended yet, and may still become another line. */
    private var promptPending = false

    /** Set once the tool is gone, or given up: what it asks from then on is asked of nobody. */
    var isOver = false
        private set

    fun hasQuestion(): Boolean = question != null

    /**
     * An answer is about to be given: the tool goes on. Called before the answer is written, so that what
     * the tool asks next is not taken for answered. @return true, the status changed
     */
    fun answered(): Boolean {
        if (!outcome.isFinal && question == null && status == "Waiting for your answer") {
            status = starting
        }
        return true
    }

    /**
     * The tool has waited for a paste long enough, see [waitsForPaste]: if it still does, and has not asked
     * in the meantime, the submission has failed. The look and the change are one step for whoever calls
     * this under a lock. @return whether it was given up, and is to be stopped
     */
    fun giveUpWaitingForPaste(): Boolean {
        if (!waitsForPaste || isOver) {
            return false
        }
        failed(notLoggedIn())
        return true
    }

    /** The question that is waiting for its answer, once. */
    fun takeQuestion(): Question? {
        val asked = question ?: return null
        question = null
        return asked
    }

    private var asks = false
    private var problem: String? = null
    private var sawEvents = false
    private val errorPending = StringBuilder()
    private val line = StringBuilder()
    private var escape: StringBuilder? = null
    private var color = 0
    private var lineColor = 0
    private var lastErrorLine: String? = null
    private var guessedVerdict: Pair<String, Outcome>? = null
    private var lastLine: String? = null

    /** @return true if what is shown about the submission changed */
    fun standardError(text: String): Boolean {
        if (eventTooLong) {
            // given up: nothing more is read of it
            return false
        }
        errorPending.append(text)
        var changed = false
        while (true) {
            val end = errorPending.indexOf("\n")
            if (end == -1) {
                break
            }
            val current = errorPending.substring(0, end).trimEnd('\r')
            errorPending.delete(0, end + 1)
            if (current.startsWith(PREFIX)) {
                if (current.length > EVENT_LIMIT) {
                    return tooLong()
                }
                changed = event(current.substring(PREFIX.length)) || changed
            } else if (current.isNotBlank()) {
                lastErrorLine = strip(current)
                addToLog(lastErrorLine!!)
                changed = true
            }
        }
        // What is left is a line that is not ended yet. One that tells or asks something is kept whole,
        // however many pieces it comes in: a question that is dropped is waited on for ever. It has a
        // length of its own it cannot go over; any other line that long is not one anybody will read,
        // and the buffer is kept from growing with it.
        if (errorPending.startsWith(PREFIX)) {
            if (errorPending.length > EVENT_LIMIT) {
                return tooLong()
            }
        } else if (errorPending.length > LINE_LIMIT) {
            errorPending.setLength(0)
        }
        return changed
    }

    /**
     * Whether the tool sent a "##submitter" line longer than such a line can be: the submission has failed
     * then, and the tool is to be stopped, as what it said or asked is not known.
     */
    var eventTooLong = false
        private set

    private fun tooLong(): Boolean {
        errorPending.setLength(0)
        eventTooLong = true
        failed(EVENT_TOO_LONG)
        return true
    }

    private fun event(json: String): Boolean {
        val event = try {
            JsonParser.parseString(json).asJsonObject
        } catch (e: Exception) {
            return false
        }
        sawEvents = true
        fun string(key: String) = event.get(key)?.takeIf { it.isJsonPrimitive }?.asString
        when (string("event")) {
            "submitted" -> {
                // a judge without a page per submission gives only an id
                submissionUrl = string("url")?.takeIf { Web.isWebAddress(it) } ?: submissionUrl
                if (!outcome.isFinal && status == "Submitting") {
                    status = "Submitted"
                }
            }
            "progress" -> if (!outcome.isFinal) {
                status = string("text") ?: status
            }
            "ask" -> if (!isOver) {
                val options = event.get("options")?.takeIf { it.isJsonArray }?.asJsonArray
                    ?.mapNotNull { it.takeIf { option -> option.isJsonPrimitive }?.asString } ?: emptyList()
                question = Question(string("kind"), string("text") ?: "", options, string("detail") ?: "",
                    string("site") ?: "", string("field"), ++questionsAsked)
                waitsForPaste = false
                asks = true
                if (!outcome.isFinal) {
                    status = "Waiting for your answer"
                }
            }
            "error" -> {
                // why the tool is about to give up: an answer that was not given, or could not be used
                problem = string("text") ?: problem
            }
            "verdict" -> {
                status = string("text") ?: status
                outcome = when (string("outcome")) {
                    "accepted" -> Outcome.ACCEPTED
                    "partial" -> Outcome.PARTIAL
                    "rejected" -> Outcome.REJECTED
                    else -> Outcome.UNKNOWN
                }
            }
            else -> return false
        }
        return true
    }

    /** @return true if what is shown about the submission changed */
    fun standardOutput(text: String): Boolean {
        var changed = false
        for (c in text) {
            val sequence = escape
            if (sequence != null) {
                sequence.append(c)
                if (sequence.length > 64) {
                    // not an escape sequence anybody sends
                    escape = null
                } else if (sequence.length == 2 && c != '[') {
                    escape = null
                } else if (sequence.length > 2 && c in '@'..'~') {
                    escape = null
                    if (c == 'm') {
                        color = colorOf(sequence.substring(2, sequence.length - 1))
                    }
                }
                continue
            }
            when (c) {
                '\u001B' -> escape = StringBuilder().append(c)
                '\b' -> if (line.isNotEmpty()) {
                    line.setLength(line.length - 1)
                }
                '\r' -> {
                }
                '\n' -> {
                    finishLine()
                    changed = true
                }
                else -> {
                    if (line.isBlank()) {
                        lineColor = color
                    }
                    if (line.length < LINE_LIMIT) {
                        line.append(c)
                    }
                }
            }
        }
        if (!sawEvents && !outcome.isFinal && line.isNotBlank() && line.toString().trim() != status) {
            // a status line being redrawn in place
            status = line.toString().trim()
            changed = true
        }
        // A tool that asks for a paste and waits need not end the line it asks with: the question is
        // known by the text that is there. If the line goes on, it was none.
        if (line.isNotBlank()) {
            val prompt = !asks && !isOver && line.toString().trim() == PASTE_PROMPT
            if (prompt && !waitsForPaste) {
                waitsForPaste = true
                promptPending = true
                changed = true
            } else if (!prompt && promptPending) {
                waitsForPaste = false
                promptPending = false
            }
        }
        return changed
    }

    private fun finishLine() {
        val text = line.toString().trimEnd()
        line.setLength(0)
        if (text.isBlank()) {
            return
        }
        addToLog(text)
        // one that asks through the IDE prints the same line, before or after its question arrives here
        if (!asks && !isOver && text.trim() == PASTE_PROMPT) {
            waitsForPaste = true
        } else if (promptPending) {
            // the line that looked like the question went on to be another
            waitsForPaste = false
        }
        promptPending = false
        val url = URL.find(text)
        if (url != null) {
            if (!sawEvents && Web.isWebAddress(url.groupValues[1])) {
                submissionUrl = url.groupValues[1]
            }
            return
        }
        lastLine = text.trim()
        if (login && !outcome.isFinal && question == null && lastLine != PASTE_PROMPT) {
            // What a login says is what there is to see of it: a code to type in at the judge, say, which
            // it then waits for
            status = lastLine!!
        }
        if (guessedVerdict == null) {
            val guess = when (lineColor) {
                GREEN -> Outcome.ACCEPTED
                RED -> Outcome.REJECTED
                DARK_YELLOW -> Outcome.PARTIAL
                else -> when {
                    lineColor != 0 -> null
                    ACCEPTED_WORDS.containsMatchIn(text) -> Outcome.ACCEPTED
                    PARTIAL_WORDS.containsMatchIn(text) -> Outcome.PARTIAL
                    REJECTED_WORDS.containsMatchIn(text) -> Outcome.REJECTED
                    else -> null
                }
            }
            if (guess != null) {
                guessedVerdict = text.trim() to guess
            }
        }
    }

    /** The log keeps its tail: the verdict and its breakdown are at the end. */
    private fun addToLog(text: String) {
        log.append(text).append('\n')
        if (log.length > 2 * LOG_LIMIT) {
            log.delete(0, log.length - LOG_LIMIT)
        }
    }

    /** The tool has exited. */
    fun finished(exitCode: Int) {
        standardError("\n")
        if (line.isNotBlank()) {
            finishLine()
        }
        // nobody is there to take an answer
        isOver = true
        question = null
        waitsForPaste = false
        if (outcome.isFinal) {
            return
        }
        if (login && exitCode == 0) {
            // A login has no verdict: how the tool ended says whether it worked, and what it said last
            // says what it did ("Already logged in", which is not looked into, is not "Logged in")
            // one that could not keep the session says so and ends well all the same: that is not all well
            val warning = lastErrorLine?.takeIf { it.startsWith("Warning", ignoreCase = true) }
            outcome = if (warning != null) Outcome.PARTIAL else Outcome.ACCEPTED
            status = warning ?: lastLine?.takeIf { it.isNotBlank() && it != PASTE_PROMPT } ?: LOGGED_IN
            return
        }
        val guess = guessedVerdict
        when {
            exitCode != 0 -> {
                outcome = Outcome.FAILED
                val said = problem ?: lastErrorLine ?: lastLine ?: "submitter exited with status $exitCode"
                // a submitter that cannot ask through the IDE, wanting a login
                status = if (said.contains("not a terminal")) notLoggedIn() else said
            }
            guess != null && !sawEvents -> {
                status = guess.first
                outcome = guess.second
            }
            else -> {
                outcome = Outcome.UNKNOWN
                status = lastLine ?: "No verdict"
            }
        }
    }

    /** The tool could not be started or was stopped. */
    fun failed(message: String) {
        isOver = true
        question = null
        waitsForPaste = false
        if (!outcome.isFinal) {
            outcome = Outcome.FAILED
            status = message
        }
    }

    companion object {
        const val PREFIX = "##submitter "

        /** What a submitter that cannot ask through the IDE prints before it waits for cookies to be pasted. */
        const val PASTE_PROMPT = "Paste the JSON cookies array:"
        const val NOT_LOGGED_IN = "Not logged in, and this submitter cannot ask for a login here: update it, or " +
            "run `submitter login <address of the problem>` in a terminal"
        const val LOGGED_IN = "Logged in"
        const val LOGIN_NOT_ASKED = "This submitter cannot ask for a login here: update it, or run `submitter login " +
            "<judge>` in a terminal, in the directory of the project"
        private const val LOG_LIMIT = 8000
        private const val LINE_LIMIT = 4000

        /** How long a "##submitter" line can be, in characters: a question has options and a detail in it. */
        const val EVENT_LIMIT = 1 shl 20
        const val EVENT_TOO_LONG = "The submitter sent a message of more than 1 MiB, which is not read: it was stopped"
        private const val GREEN = 1
        private const val RED = 2
        private const val DARK_YELLOW = 3
        private const val OTHER = 4
        private val URL = Regex("^\\s*Submission url:\\s*(\\S+)", RegexOption.IGNORE_CASE)
        private val ANSI = Regex("\u001B\\[[0-9;?]*[@-~]")
        private val ACCEPTED_WORDS = Regex("^\\s*(accepted|ok\\b|ac\\b|correct|passed)", RegexOption.IGNORE_CASE)
        private val PARTIAL_WORDS = Regex("^\\s*partial", RegexOption.IGNORE_CASE)
        private val REJECTED_WORDS = Regex(
            "^\\s*(wrong|time limit|memory limit|runtime|run-time|compil|fail|reject|idle|presentation|output limit|" +
                "crash|skipp|challeng|hack|security|incorrect|tle\\b|mle\\b|wa\\b|re\\b|ce\\b)", RegexOption.IGNORE_CASE)

        fun strip(text: String): String = ANSI.replace(text, "")

        /** Colour of a "select graphic rendition" sequence: 3x/9x and 38;5;n forms. */
        private fun colorOf(parameters: String): Int {
            val numbers = parameters.split(';').mapNotNull { it.toIntOrNull() }
            if (numbers.isEmpty() || numbers == listOf(0) || numbers == listOf(39)) {
                return 0
            }
            val index = when {
                numbers.size >= 3 && numbers[0] == 38 && numbers[1] == 5 -> numbers[2]
                else -> numbers.firstOrNull { it in 30..37 }?.minus(30)
                    ?: numbers.firstOrNull { it in 90..97 }?.minus(82)
                    ?: return OTHER
            }
            return when (index) {
                2, 10 -> GREEN
                1, 9 -> RED
                3 -> DARK_YELLOW
                else -> OTHER
            }
        }
    }
}
