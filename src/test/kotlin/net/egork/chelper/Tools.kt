package net.egork.chelper

import com.intellij.openapi.util.SystemInfo
import net.egork.chelper.rust.RustWorkspace

/**
 * A test, or a part of one, that needs something the machine may not have says so here, and is passed over
 * if this returns true:
 *
 *     if (missing("ScenarioTest.testPython", Tools.noPython())) return
 *
 * One line on the standard error names the test and what is not there. Where the environment variable
 * CHELPER_REQUIRE_TOOLS is set, as it is where the tests are run for everybody, nothing is passed over:
 * the test fails instead.
 *
 * @param what the test, and the part of it if it is not the whole
 * @param why what is not there; null if everything is, and then nothing is said and false returned
 * @param optional for what no machine is asked to have: said, and never a failure
 */
fun missing(what: String, why: String?, optional: Boolean = false): Boolean {
    if (why == null) {
        return false
    }
    if (!optional && !System.getenv("CHELPER_REQUIRE_TOOLS").isNullOrEmpty()) {
        throw AssertionError("$what cannot be run: $why (and CHELPER_REQUIRE_TOOLS is set, so it is not passed over)")
    }
    System.err.println("SKIPPED $what: $why")
    return true
}

/** What the tests that run real tools look for, each as the plugin itself would run it. */
object Tools {
    /** Whether the command runs here and ends with 0. */
    fun available(vararg command: String): Boolean = synchronized(known) {
        known.getOrPut(command.toList()) {
            try {
                ProcessBuilder(*command).redirectErrorStream(true).start()
                    .also { it.outputStream.close(); it.inputStream.readBytes() }.waitFor() == 0
            } catch (e: Exception) {
                false
            }
        }
    }

    /** What was looked for already: the machine does not change while the tests run. */
    private val known = HashMap<List<String>, Boolean>()

    /** The name Python has on this machine for the plugin, see [RustWorkspace.pythonCommand]. */
    val python: String = if (SystemInfo.isWindows) "python" else "python3"

    /** A command of the test data, which calls Python python3, as it is run on this machine. */
    fun local(command: List<String>): List<String> =
        if (command.firstOrNull() == "python3") listOf(python) + command.drop(1) else command

    /** Null if Python is there: the command the project runs it with, or the name the plugin would use. */
    fun noPython(workspace: RustWorkspace? = null): String? {
        val command = workspace?.pythonCommand() ?: listOf(python)
        return if (available(*(command + "--version").toTypedArray())) null else "${command.joinToString(" ")} is not there"
    }

    /**
     * Null if a C++ task can be built: cmake is there, and a compiler. On Windows cmake finds Visual
     * Studio by itself, so none has to be on the PATH there.
     */
    fun noCpp(): String? = when {
        !available("cmake", "--version") -> "cmake is not there"
        SystemInfo.isWindows || available("c++", "--version") || available("cl") -> null
        else -> "there is no C++ compiler (c++ or cl)"
    }

    /** The directory for cargo to build in, the chelper.test.rustCargo system property. */
    val cargoTarget: String? get() = System.getProperty("chelper.test.rustCargo")

    /** Null if a Rust task can be built: cargo is there and was given a directory to build in. */
    fun noCargo(): String? = when {
        cargoTarget == null -> "the chelper.test.rustCargo system property (-PchelperTestRustCargo=<directory>) is not set"
        !available("cargo", "--version") -> "cargo is not there"
        else -> null
    }

    /** Null if there is a shell to run the stand-ins of the submitter with. */
    fun noShell(): String? = if (available("sh", "-c", "exit 0")) null else "sh is not there"
}
