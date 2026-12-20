package net.egork.chelper

import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import net.egork.chelper.rust.Language
import net.egork.chelper.rust.RustActions
import net.egork.chelper.rust.RustSettings
import net.egork.chelper.rust.RustSettingsDialog
import net.egork.chelper.rust.RustStarter
import net.egork.chelper.rust.RustTaskSettings
import net.egork.chelper.rust.RustTasks
import net.egork.chelper.rust.RustWorkspace
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * A project with nothing in it becomes a Rust project of tasks by saving the project settings. With the
 * chelper.test.rustCargo system property, a directory for cargo to build in, a task of such a project is
 * also built and run (the first time this downloads what its build script needs).
 */
class RustStarterTest : JavaCodeInsightFixtureTestCase() {
    private lateinit var root: File

    override fun setUp() {
        super.setUp()
        root = File(project.basePath!!)
        root.mkdirs()
        project.getService(RustWorkspace.Holder::class.java).forget()
    }

    private val task = """{"name": "A. Sum", "group": "Codeforces - Probe Round", "url": "https://codeforces.com/contest/1/problem/A",
        "interactive": false, "timeLimit": 1000, "tests": [{"input": "2\n1 2\n-3 4\n", "output": "3\n1\n"}],
        "testType": "multiNumber", "input": {"type": "stdin"}, "output": {"type": "stdout"}}"""

    fun testTheListOfFilesIsWhatThereIs() {
        val directory = File("src/main/resources/starter/rust")
        val files = directory.walkTopDown().filter { it.isFile && it.name != "files.txt" }
            .map { it.relativeTo(directory).path.replace('\\', '/') }.sorted().toList()
        assertEquals(files, RustStarter.files().sorted())
    }

    fun testEmptyProject() {
        assertNull(RustWorkspace.of(project))
        assertTrue(RustStarter.isNeeded(root.toPath(), RustSettings()))

        RustActions.configure(project, RustSettings(), true)

        val workspace = RustWorkspace.of(project)
        assertNotNull("the project is a Rust project now", workspace)
        workspace!!
        assertFalse(RustStarter.isNeeded(root.toPath(), workspace.settings))
        assertTrue(File(root, "chelper.properties").readText().contains("language=rust"))
        val manifest = File(root, "Cargo.toml").readText()
        for (crate in listOf("algo_lib", "main", "tester")) {
            assertTrue(manifest, manifest.contains("    \"$crate\",\n"))
            assertTrue(File(root, "$crate/Cargo.toml").isFile)
        }
        // what is built, what a run leaves, and where the submitter keeps its sessions
        assertEquals("target/\n*.out\n# the sessions the submitter keeps: what is in it logs in to a judge as you\n.submitter_cookies.json\n",
            File(root, ".gitignore").readText())
        assertEquals(listOf("brute", "checker", "extra_tests", "interactor", "run_twice", "stress"), RustTaskSettings.parts(workspace))
        // the tester is a program that runs a solution as a process, and the parts of a task are programs too
        assertTrue(workspace.processTester)

        // and tasks can be made
        val created = RustTasks.create(workspace, RustTasks.parse(task))
        assertEquals("a_sum", created.task)
        val main = File(root, "tasks/a_sum/src/main.rs").readText()
        assertTrue(main, main.contains("pub static TEST_TYPE: TestType = TestType::MultiNumber;"))
        assertFalse(main, main.contains("$"))
        assertTrue(File(root, "Cargo.toml").readText().contains("    \"tasks/a_sum\",\n"))
        assertEquals("2\n1 2\n-3 4\n", File(root, "tasks/a_sum/tests/1.in").readText())
        assertEquals(File(root, "tasks/a_sum/src/bin/a_sum_stress.rs"), RustTaskSettings.createPart(workspace, "a_sum", "stress").toFile())
        assertTrue(File(root, "tasks/a_sum/src/bin/a_sum_stress.rs").readText().startsWith("// The stress set of a_sum: prints a test."))
        assertEquals(listOf("cargo", "run", "--quiet", "--package", "tester", "--", "run", "a_sum", "--release"),
            (net.egork.chelper.rust.RustSupport.configuration(project, "a_sum", false).configuration as net.egork.chelper.rust.RustTaskConfiguration).testerCommand(true))

        // what the IDE builds before the run is what the tester gives to cargo
        assertEquals(listOf("cargo", "build", "--package", "a_sum", "--bins"),
            (net.egork.chelper.rust.RustSupport.configuration(project, "a_sum", false).configuration as net.egork.chelper.rust.RustTaskConfiguration).buildCommand(workspace))

        // whatever the build and the arguments for cargo are: the tester is given a_sum and what is for
        // cargo, puts "--package a_sum --bins" before that, and the IDE builds with the same
        val runs = net.egork.chelper.rust.RustSupport.configuration(project, "a_sum", false).configuration as net.egork.chelper.rust.RustTaskConfiguration
        for ((release, typed) in listOf(false to "", true to "", true to "--features x -r", false to "--profile fast", true to "--profile=fast --config \"a b\"")) {
            RustTaskSettings.setRelease(workspace, "a_sum", release)
            workspace.settings.cargoArguments = typed
            val launch = runs.launch(workspace)
            assertEquals(runs.cargoCommand(workspace, true), launch.run)
            assertEquals(runs.buildCommand(workspace), launch.build)
            assertEquals(listOf("cargo", "run", "--quiet", "--package", "tester", "--", "run", "a_sum"), launch.run.take(8))
            val told = launch.run.drop(8)
            val split = told.indexOf("--").let { if (it < 0) told.size else it }
            // as main.rs of the tester takes them apart
            val forCargo = (if ("--release" in told.take(split)) listOf("--release") else emptyList()) + told.drop(split + 1)
            assertEquals("$release $typed", listOf("cargo", "build", "--package", "a_sum", "--bins") + forCargo, launch.build)
            assertEquals("$release $typed", release && "profile" !in typed, "--release" in launch.build)
        }
        RustTaskSettings.setRelease(workspace, "a_sum", false)
        workspace.settings.cargoArguments = ""

        runner(workspace, runs)

        // a task that would have the name of a part of another gets a name of its own
        val namesake = RustTasks.create(workspace, RustTasks.parse(task.replace("A. Sum", "X checker").replace("problem/A", "problem/X")))
        assertEquals("x_checker_2", namesake.task)
        assertFalse(namesake.existed)
        RustTasks.archive(workspace, "x_checker_2", RustTasks.Archive.DELETE)

        // nothing of the project is written over when it is set up again
        File(root, "templates/main.rs").appendText("// mine\n")
        File(root, "algo_lib/src/lib.rs").appendText("// mine\n")
        File(root, "templates/snippets.rs").delete()
        assertEquals(listOf("the templates in templates"), RustStarter.create(root.toPath(), workspace.settings))
        assertTrue(File(root, "templates/main.rs").readText().endsWith("// mine\n"))
        assertTrue(File(root, "algo_lib/src/lib.rs").readText().endsWith("// mine\n"))
        val snippets = RustTasks.snippets(File(root, "templates/snippets.rs").readText())
        assertEquals("Single", snippets["single"])
        assertEquals("    let input = algo_lib::io::input::Input::new(Box::new(std::io::stdin()));", snippets["main/stdin"])
        assertTrue(snippets.getValue("main/regex").endsWith("Input::new(Box::new(in_file));"))
        assertEquals(10, snippets.size)

        // a file of its own is used instead of the piece
        File(root, "templates/multi_number.rs").writeText("MultiEof")
        val other = RustTasks.create(workspace, RustTasks.parse(task.replace("A. Sum", "B. Sum").replace("problem/A", "problem/B")))
        assertTrue(File(root, "tasks/${other.task}/src/main.rs").readText().contains("TestType::MultiEof;"))
        File(root, "templates/multi_number.rs").delete()
        assertEquals(1, Regex("\"algo_lib\"").findAll(File(root, "Cargo.toml").readText()).count())

        cargo(workspace)
    }

    /** Builds and runs the task for real: its tests pass, and the submission it wrote stands on its own. */
    private fun cargo(workspace: RustWorkspace) {
        if (missing("${javaClass.simpleName}.$name: building a task for real", Tools.noCargo())) {
            return
        }
        val target = Tools.cargoTarget!!
        val main = File(root, "tasks/a_sum/src/main.rs")
        main.writeText(main.readText().replaceFirst("    \n", "    let a: i64 = input.read();\n    let b: i64 = input.read();\n    out.println(a + b);\n"))
        fun run(vararg command: String, input: String = ""): String {
            val builder = ProcessBuilder(*command).directory(root).redirectErrorStream(true)
            builder.environment()["CARGO_TARGET_DIR"] = target
            val process = builder.start()
            process.outputStream.use { it.write(input.toByteArray()) }
            val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
            assertTrue(output, process.waitFor(20, TimeUnit.MINUTES))
            assertEquals(output, 0, process.exitValue())
            return output
        }
        val output = run("cargo", "run", "--quiet", "--package", "tester", "--", "run", "a_sum")
        assertTrue(output, output.contains("tests passed"))
        assertFalse(output, output.contains("failed"))
        val submission = File(root, "main/src/main.rs").readText()
        assertTrue(submission, submission.contains("fn solve(") && submission.contains("pub struct Input"))
        built(workspace, main)
        stressed(main, target)
        generated(workspace, target)
        assertFalse(submission, submission.contains("tester") || submission.contains("feature"))
        assertEquals("7\n", run("cargo", "run", "--quiet", "--package", "main", input = "1\n3 4\n").takeLast(2))

        // archived with its tests, it is an example of the library, which the tester runs as a test
        File(root, "chelper.properties").appendText("enableUnitTests=true\ntestDirectory=algo_lib/tests\n")
        project.getService(RustWorkspace.Holder::class.java).forget()
        val testing = RustWorkspace.of(project)!!
        assertTrue(RustTasks.canArchiveWithTests(testing))
        RustTasks.archive(testing, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS)
        assertFalse(File(root, "tasks/a_sum").exists())
        assertTrue(File(root, "algo_lib/examples/a_sum.rs").isFile && File(root, "algo_lib/examples/a_sum_stress.rs").isFile)
        assertTrue(File(root, "algo_lib/tests/a_sum/task.json").isFile)
        assertEquals("2\n1 2\n-3 4\n", File(root, "algo_lib/tests/a_sum/tests/1.in").readText())
        assertFalse(File(root, "algo_lib/tests/a_sum/tests/1.out").exists())
        val kept = run("cargo", "run", "--quiet", "--package", "tester", "--", "tests")
        assertTrue(kept, kept.replace(Regex("\\u001B\\[[0-9;]*m"), "").contains("All 1 tasks passed"))
        // and the archive has the solution with its part, to restore the task from
        val archived = File(root, "archive").walkTopDown().filter { it.isFile }.map { it.name }.sorted().toList()
        assertEquals(listOf("a_sum.json", "a_sum.rs", "a_sum_stress.rs"), archived)
        assertTrue(File(root, "archive").walkTopDown().single { it.name == "a_sum_stress.rs" }.path.replace('\\', '/')
            .endsWith("/a_sum/src/bin/a_sum_stress.rs"))
        val restored = RustTasks.restore(testing, File(root, "archive").walkTopDown().single { it.name == "a_sum.rs" }.toPath())
        assertEquals("a_sum", restored.task)
        assertTrue(File(root, "tasks/a_sum/src/bin/a_sum_stress.rs").isFile && !File(root, "tasks/a_sum/src/a_sum_stress.rs").exists())
    }

    /**
     * A stress run asks the programs of a task for one test after another instead of starting them for
     * every test: a test that fails is run once more by programs started for it, and that run is the one
     * told of; a solution that fails only because of what it kept from the tests before is said to be that.
     */
    private fun generated(workspace: RustWorkspace, target: String) {
        val part = RustTaskSettings.createPart(workspace, "a_sum", "extra_tests").toFile()
        try {
            val written = part.readText()
            assertTrue(written, written.contains("const TESTS: u64 = 1;") && written.contains("    // out.println(n);\n"))
            part.writeText(written.replace("const TESTS: u64 = 1;", "const TESTS: u64 = 3;")
                .replace("    // out.println(n);\n", "    out.println(format!(\"1\\n{number} 100\"));\n"))
            fun run(vararg told: Pair<String, String>, succeeds: Boolean = true): String {
                val builder = ProcessBuilder("cargo", "run", "--quiet", "--package", "tester", "--", "run", "a_sum")
                    .directory(root).redirectErrorStream(true)
                builder.environment()["CARGO_TARGET_DIR"] = target
                told.forEach { builder.environment()[it.first] = it.second }
                val process = builder.start()
                process.outputStream.close()
                val output = net.egork.chelper.rust.RustBuild.plain(process.inputStream.readBytes().toString(Charsets.UTF_8))
                assertTrue(output, process.waitFor(20, TimeUnit.MINUTES))
                assertEquals(output, succeeds, process.exitValue() == 0)
                return output
            }
            // the generated tests are run after the stored ones, and said to be where no stored test is
            val all = run("CHELPER_TEAMCITY" to "1")
            assertTrue(all, all.contains("##teamcity[testStarted name='Extra test 2' locationHint='chelper-extra://a_sum/2']") &&
                all.contains("name='Extra test 1'") && all.contains("name='Test 1'"))
            // one of them is run by its number, with no stored test, or with the stored tests that are named
            val one = run("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "2")
            assertTrue(one, one.contains("name='Extra test 2'") && !one.contains("name='Extra test 1'") && !one.contains("name='Extra test 3'") &&
                !one.contains("name='Test 1'"))
            // (a number is one however many noughts are before it; none of them chosen, and no stored test named, nothing is run)
            val padded = run("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "003")
            assertTrue(padded, padded.contains("testStarted name='Extra test 3' locationHint='chelper-extra://a_sum/3']") && !padded.contains("name='Extra test 1'"))
            val nothing = run("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "")
            assertTrue(nothing, !nothing.contains("testStarted"))
            val named = run("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "1", "CHELPER_TESTS" to "1")
            assertTrue(named, named.contains("name='Extra test 1'") && !named.contains("name='Extra test 2'") && named.contains("name='Test 1'"))
            assertTrue(named, named.indexOf("name='Test 1'") < named.indexOf("name='Extra test 1'"))
            // not with stored tests that are chosen and no generated one; several of them, as they are counted
            assertFalse(run("CHELPER_TEAMCITY" to "1", "CHELPER_TESTS" to "1").contains("Extra test"))
            val both = run("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "3, 1,01,3")
            assertTrue(both, !both.contains("name='Extra test 2'") && !both.contains("name='Test "))
            assertEquals(both, listOf(1, 1), listOf("testStarted name='Extra test 1'", "testStarted name='Extra test 3'").map { both.split(it).size - 1 })
            assertFalse(run("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "", "CHELPER_TESTS" to "1").contains("Extra test"))
            // one that is not there is a test that failed: it was there when it was chosen
            // (and is said to be where a test of that number would be, for it to be run again as the one that failed)
            val missing = run("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "2,7,7,x,0", succeeds = false)
            assertTrue(missing, missing.contains("testStarted name='Extra test 7' locationHint='chelper-extra://a_sum/7']") &&
                missing.contains("testFailed name='Extra test 7' message='there is no generated test 7: a_sum_extra_tests.rs has 3'") &&
                missing.contains("testFinished name='Extra test 2'") && !missing.contains("name='Extra test 1'"))
            assertEquals(missing, listOf(1, 1, 1), listOf("testFailed name='Extra test 7'", "testFailed name='Extra test x'", "testFailed name='Extra test 0'")
                .map { missing.split(it).size - 1 })
            // and is left for a debugger where it is told: a generated test is no file otherwise
            assertFalse(File(root, "kept_extra").exists())
            run("CHELPER_EXTRA_TESTS" to "2", "CHELPER_RUN_INPUTS" to "kept_extra")
            assertEquals("1\n2 100\n", File(root, "kept_extra/extra.in").readText())
            assertFalse(File(root, "kept_extra/extra.ans").exists())
            // with its answer, where the task has a slow solution that is right; what the test before it left is gone
            val brute = File(root, "tasks/a_sum/src/bin/a_sum_brute.rs")
            brute.writeText("fn main() {\n    let text = std::io::read_to_string(std::io::stdin()).unwrap();\n" +
                "    let numbers: Vec<i64> = text.split_whitespace().map(|number| number.parse().unwrap()).collect();\n" +
                "    println!(\"{}\", numbers[1] + numbers[2]);\n}\n")
            try {
                run("CHELPER_EXTRA_TESTS" to "1", "CHELPER_RUN_INPUTS" to "kept_extra")
                assertEquals("1\n1 100\n", File(root, "kept_extra/extra.in").readText())
                assertEquals("101\n", File(root, "kept_extra/extra.ans").readText())
            } finally {
                brute.delete()
            }
            run("CHELPER_EXTRA_TESTS" to "2", "CHELPER_RUN_INPUTS" to "kept_extra")
            assertEquals(listOf("extra.in"), File(root, "kept_extra").list()!!.filter { it.startsWith("extra.") }.sorted())
            // a test that is not there leaves nothing, nor what the one before it left
            run("CHELPER_EXTRA_TESTS" to "7", "CHELPER_RUN_INPUTS" to "kept_extra", succeeds = false)
            assertEquals(emptyList<String>(), File(root, "kept_extra").list()!!.filter { it.startsWith("extra.") })
            // nor does one that could not be made
            run("CHELPER_EXTRA_TESTS" to "2", "CHELPER_RUN_INPUTS" to "kept_extra")
            assertTrue(File(root, "kept_extra/extra.in").isFile)
            val makes = part.readText()
            part.writeText(makes.replace("    let number: u64 = number.parse().unwrap();\n", "    let number: u64 = number.parse().unwrap();\n    std::process::exit(1);\n"))
            assertTrue(part.readText() != makes)
            val unmade = run("CHELPER_EXTRA_TESTS" to "2", "CHELPER_RUN_INPUTS" to "kept_extra", succeeds = false)
            assertTrue(unmade, unmade.contains("a_sum_extra_tests.rs failed"))
            assertEquals(unmade, emptyList<String>(), File(root, "kept_extra").list()!!.filter { it.startsWith("extra.") })
            assertTrue(net.egork.chelper.rust.RustDebugRunner.leavesExtra(workspace))
        } finally {
            File(root, "kept_extra").deleteRecursively()
            part.delete()
        }
    }

    private fun stressed(main: File, target: String) {
        val solution = main.readText()
        val stress = File(root, "tasks/a_sum/src/bin/a_sum_stress.rs")
        val generator = stress.readText()
        assertTrue(solution, solution.contains("CHELPER_SERVE"))
        assertTrue(generator, generator.contains("CHELPER_SERVE") && generator.contains("    // out.println(n);\n"))
        stress.writeText(generator.replace("    // out.println(n);\n",
            "    let a: i64 = random.random_range(1..=20);\n    out.println(format!(\"1\\n{a} 5\"));\n"))
        fun stress(body: String, serve: Boolean = true): String {
            main.writeText(solution.replace("    out.println(a + b);\n", body))
            assertTrue(body, main.readText().contains(body))
            File(root, "tasks/a_sum/tests").listFiles { file -> file.name.startsWith("_") }?.forEach { it.delete() }
            val builder = ProcessBuilder("cargo", "run", "--quiet", "--package", "tester", "--", "run", "a_sum")
                .directory(root).redirectErrorStream(true)
            builder.environment()["CARGO_TARGET_DIR"] = target
            builder.environment()["CHELPER_STRESS"] = "1"
            if (!serve) {
                builder.environment()["CHELPER_STRESS_SERVE"] = "0"
            }
            val process = builder.start()
            process.outputStream.close()
            val output = net.egork.chelper.rust.RustBuild.plain(process.inputStream.readBytes().toString(Charsets.UTF_8))
            assertTrue(output, process.waitFor(20, TimeUnit.MINUTES))
            assertEquals(output, 1, process.exitValue())
            assertTrue(output, File(root, "tasks/a_sum/tests/_1.in").isFile)
            return output
        }
        try {
            // a test the solution fails on is found, and told of as a test that was run alone is
            val crashed = stress("    if a == 7 { panic!(\"seven\"); }\n    out.println(a + b);\n")
            assertTrue(crashed, Regex("Generated test \\d+ failed and is now test _1: Runtime Error \\(exit code 101, a panic\\)").containsMatchIn(crashed))
            assertTrue(crashed, crashed.contains("seven") && crashed.contains("Input:\n1\n7 5"))
            assertEquals("1\n7 5\n", File(root, "tasks/a_sum/tests/_1.in").readText())
            // one that fails for what it kept from the tests before, which is no failure of that test
            val kept = "    static CALLS: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);\n" +
                "    if CALLS.fetch_add(1, std::sync::atomic::Ordering::SeqCst) == 300 { panic!(\"again\"); }\n    out.println(a + b);\n"
            val together = stress(kept)
            assertTrue(together, together.contains("Runtime Error (it ended, only when it is run after other tests in one process: " +
                "started for this test alone it passes"))
        } finally {
            main.writeText(solution)
            stress.writeText(generator)
            File(root, "tasks/a_sum/tests").listFiles { file -> file.name.startsWith("_") }?.forEach { it.delete() }
        }
    }

    /**
     * The build the IDE does before a run: the warning of the compiler is read with its place, and a
     * tester that is told of that build does not show it once more.
     */
    private fun built(workspace: RustWorkspace, main: File) {
        val solution = main.readText()
        try {
            main.writeText(solution.replaceFirst("    out.println(a + b);\n", "    let never_used = 5;\n    out.println(a + b);\n"))
            assertTrue(main.readText() != solution)
            val configuration = net.egork.chelper.rust.RustSupport.configuration(project, "a_sum", false).configuration as net.egork.chelper.rust.RustTaskConfiguration
            val command = net.egork.chelper.rust.RustBuild.command(configuration.buildCommand(workspace))
            fun cargo(vararg extra: Pair<String, String>, tester: Boolean): Pair<Int, String> {
                val builder = ProcessBuilder(if (tester) configuration.testerCommand(false) else command).directory(root)
                builder.environment()["CARGO_TARGET_DIR"] = Tools.cargoTarget!!
                extra.forEach { builder.environment()[it.first] = it.second }
                if (tester) builder.redirectErrorStream(true) else builder.redirectError(ProcessBuilder.Redirect.DISCARD)
                val process = builder.start()
                process.outputStream.close()
                // without its colours: cargo colours what it says where it is told to, as it is where the tests of the project are run
                val output = net.egork.chelper.rust.RustBuild.plain(process.inputStream.readBytes().toString(Charsets.UTF_8))
                assertTrue(output, process.waitFor(20, TimeUnit.MINUTES))
                return process.exitValue() to output
            }
            val (code, said) = cargo(tester = false)
            assertEquals(said, 0, code)
            val warnings = said.lines().map { net.egork.chelper.rust.RustBuild.parse(it) }
                .filterIsInstance<net.egork.chelper.rust.RustBuild.Line.Compiler>().map { it.message }
                .filter { it.kind == com.intellij.build.events.MessageEvent.Kind.WARNING }
            assertEquals(said, 1, warnings.size)
            assertTrue(warnings[0].title, warnings[0].title.contains("never_used"))
            assertEquals(main.toPath().toRealPath(), net.egork.chelper.rust.RustBuild.location(workspace, warnings[0].file!!)!!.toRealPath())
            assertEquals(main.readLines().indexOfFirst { it.contains("never_used") }, warnings[0].line)
            // cargo says the warning again whenever it is asked for the same: the tester by itself shows it
            val (_, alone) = cargo(tester = true)
            assertTrue(alone, alone.contains("never_used") && alone.contains("tests passed"))
            assertTrue(alone, alone.contains("Finished `"))
            // told that the build was shown and where its programs are, as the IDE tells it, it builds nothing
            // and shows the tests only: the program is the one the build of the IDE left
            fun programs(of: String) = of.lines().map { net.egork.chelper.rust.RustBuild.parse(it) }
                .filterIsInstance<net.egork.chelper.rust.RustBuild.Line.Program>().associate { it.name to it.file }
            val left = programs(cargo(tester = false).second)
            assertEquals(setOf("a_sum", "a_sum_stress"), left.keys)
            val program = File(left.getValue("a_sum"))
            val written = program.lastModified()
            val asTheIde = configuration.testerEnvironment(workspace, null, false, left)
            assertEquals("1", asTheIde["CHELPER_BUILT"])
            assertTrue(asTheIde.getValue("CHELPER_PROGRAMS").contains("a_sum="))
            val (shown, tests) = cargo(*asTheIde.map { it.key to it.value }.toTypedArray(), tester = true)
            assertEquals(tests, 0, shown)
            assertTrue(tests, tests.contains("##teamcity[testFinished") && !tests.contains("never_used") && !tests.contains("Finished `"))
            assertEquals("the tester built the task after the build of the IDE", written, program.lastModified())
            assertFalse(tests, tests.contains("built once more"))
            // told of programs that are not there, or of the build only, it builds without a word
            val (gone, rebuilt) = cargo("CHELPER_BUILT" to "1", "CHELPER_PROGRAMS" to "a_sum=" + File(root, "no-such-program").path, tester = true)
            assertEquals(rebuilt, 0, gone)
            assertTrue("a tester that builds leaves a program that is new", program.lastModified() != written)
            assertTrue(rebuilt, rebuilt.contains("tests passed") && !rebuilt.contains("never_used") && rebuilt.contains("built once more"))
            val (told, quiet) = cargo("CHELPER_BUILT" to "1", tester = true)
            assertEquals(quiet, 0, told)
            assertTrue(quiet, quiet.contains("tests passed"))
            assertFalse(quiet, quiet.contains("never_used") || quiet.contains("warning") || quiet.contains("Finished"))
            // told so of a build that is not there, of a solution that cannot be built, it shows why
            main.writeText(main.readText().replaceFirst("let never_used = 5;", "let never_used = nothing_of_the_kind;"))
            val (failed, loud) = cargo("CHELPER_BUILT" to "1", tester = true)
            assertTrue(loud, failed != 0)
            assertTrue(loud, loud.contains("nothing_of_the_kind") && loud.contains("could not be built"))
            // once, and not for each of the two builds it took
            assertEquals(loud, 1, Regex("could not compile").findAll(loud).count())
        } finally {
            main.writeText(solution)
            rebuilt(workspace)
        }
    }

    /** The submission is written by the build: it is the one of the solution as it is again. */
    private fun rebuilt(workspace: RustWorkspace) {
        val builder = ProcessBuilder(net.egork.chelper.rust.RustSupport.configuration(project, "a_sum", false).configuration
            .let { it as net.egork.chelper.rust.RustTaskConfiguration }.buildCommand(workspace)).directory(root).inheritIO()
        builder.environment()["CARGO_TARGET_DIR"] = Tools.cargoTarget!!
        val process = builder.start()
        if (!process.waitFor(20, TimeUnit.MINUTES)) {
            process.destroyForcibly()
        }
        // said, and not asserted: this is in the way out of what may have failed already
        if (process.isAlive || process.exitValue() != 0) {
            System.err.println("${javaClass.simpleName}: the task was not built again after the solution was put back")
        }
    }

    /**
     * The runner of a Rust run, with a build that is this test's: the tests are started after a build that
     * passed, told of the programs it left, and are not started after one that did not.
     */
    private fun runner(workspace: RustWorkspace, configuration: net.egork.chelper.rust.RustTaskConfiguration) {
        assertTrue(net.egork.chelper.rust.RustBuildRunner.takesPrograms(workspace))
        val settings = net.egork.chelper.rust.RustSupport.configuration(project, "a_sum", false)
        val executor = com.intellij.execution.executors.DefaultRunExecutor.getRunExecutorInstance()
        assertTrue(com.intellij.execution.runners.ProgramRunner.getRunner(executor.id, configuration) is net.egork.chelper.rust.RustBuildRunner)
        val shown = ArrayList<net.egork.chelper.rust.RustTaskConfiguration.Built?>()
        val builds = ArrayList<List<String>>()
        val told = ArrayList<String>()
        // the lifetimes of the builds that have ended
        var ended = 0
        var build: (List<String>) -> Map<String, String>? = { null }
        val runner = object : net.egork.chelper.rust.RustBuildRunner() {
            override fun show(environment: com.intellij.execution.runners.ExecutionEnvironment,
                              state: com.intellij.execution.configurations.RunProfileState): com.intellij.execution.ui.RunContentDescriptor? {
                shown.add((state as net.egork.chelper.rust.RustTaskConfiguration.PreBuilt).built)
                return null
            }

            override fun failed(environment: com.intellij.execution.runners.ExecutionEnvironment, why: com.intellij.execution.ExecutionException) {
                told.add(why.message ?: "")
            }

            override val builder: (RustWorkspace, String, List<String>, com.intellij.openapi.Disposable, () -> Boolean) -> Map<String, String>?
                get() = { _, title, command, lifetime, stopped ->
                    assertEquals("Build a_sum", title)
                    // the build is given the lifetime of the run, which is not over, and is asked to stop by nobody
                    assertFalse(stopped())
                    assertTrue(com.intellij.openapi.util.Disposer.tryRegister(lifetime, com.intellij.openapi.Disposable { ended++ }))
                    assertTrue("the build has the lock of the builds of the project", workspace.buildLock.isHeldByCurrentThread)
                    builds.add(command)
                    build(command)
                }
        }
        fun start(profile: com.intellij.execution.configurations.RunProfile = configuration): org.jetbrains.concurrency.Promise<com.intellij.execution.ui.RunContentDescriptor?> {
            // as the IDE makes it: of the configuration, or of the profile that stands for it
            val environment = com.intellij.execution.runners.ExecutionEnvironmentBuilder.create(executor, settings).runProfile(profile).build()
            assertSame(profile, environment.runProfile)
            val state = profile.getState(executor, environment)!!
            val promise = runner.execute(environment, state)
            val until = System.currentTimeMillis() + 30000
            while (promise.state == org.jetbrains.concurrency.Promise.State.PENDING && System.currentTimeMillis() < until) {
                com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
                Thread.sleep(10)
            }
            return promise
        }
        // a build that passed: the tests are started, told of the run and the programs of that build
        build = { mapOf("a_sum" to "/t/a_sum") }
        assertEquals(org.jetbrains.concurrency.Promise.State.SUCCEEDED, start().state)
        assertEquals(listOf(listOf("cargo", "build", "--package", "a_sum", "--bins")), builds)
        assertEquals(1, shown.size)
        assertEquals("the lifetime of the run ends when the tests were started", 1, ended)
        assertEquals("a_sum", shown[0]!!.task)
        assertEquals(mapOf("a_sum" to "/t/a_sum"), shown[0]!!.programs)
        assertEquals(configuration.cargoCommand(workspace, true), shown[0]!!.run)
        // one that did not, or was stopped: no tests, and the run is one that did not start
        build = { null }
        assertEquals(org.jetbrains.concurrency.Promise.State.SUCCEEDED, start().state)
        assertEquals(1, shown.size)
        // cargo that is not there: the run did not start, and the IDE says why as it does of any run
        build = { throw com.intellij.execution.ExecutionException("no cargo") }
        assertEquals(org.jetbrains.concurrency.Promise.State.SUCCEEDED, start().state)
        assertEquals(1, shown.size)
        assertEquals(listOf("no cargo"), told)
        assertEquals("with a build that failed, and with cargo that is not there", 3, ended)
        // whatever else goes wrong in a build is why the run did not start, told as that
        build = { throw IllegalStateException("odd") }
        assertEquals(org.jetbrains.concurrency.Promise.State.SUCCEEDED, start().state)
        assertEquals("Could not build a_sum: odd", told.last())
        assertEquals(1, shown.size)
        assertEquals(4, ended)
        // a second run of the task while it is being built is refused, and the task is free afterwards
        var second = ""
        build = {
            second = try {
                runner.execute(com.intellij.execution.runners.ExecutionEnvironmentBuilder.create(executor, settings).build(),
                    configuration.getState(executor, com.intellij.execution.runners.ExecutionEnvironmentBuilder.create(executor, settings).build())!!)
                "started"
            } catch (e: com.intellij.execution.ExecutionException) {
                e.message ?: ""
            }
            mapOf("a_sum" to "/t/a_sum")
        }
        assertEquals(org.jetbrains.concurrency.Promise.State.SUCCEEDED, start().state)
        assertEquals("A run of a_sum is being started already", second)
        assertFalse(workspace.buildLock.isLocked)
        assertEquals(2, shown.size)
        build = { mapOf("a_sum" to "/t/a_sum") }
        assertEquals(org.jetbrains.concurrency.Promise.State.SUCCEEDED, start().state)
        assertEquals(3, shown.size)
        // the tests that failed, run once more, are a run of the profile that stands for the task: built too
        val standsFor = object : com.intellij.execution.configurations.RunProfile,
            com.intellij.execution.configurations.WrappingRunConfiguration<net.egork.chelper.rust.RustTaskConfiguration> {
            override fun getPeer() = configuration
            override fun getState(executor: com.intellij.execution.Executor, environment: com.intellij.execution.runners.ExecutionEnvironment) =
                configuration.createState(environment, "1")
            override fun getName(): String = "failed"
            override fun getIcon(): javax.swing.Icon? = null
        }
        builds.clear()
        assertEquals(org.jetbrains.concurrency.Promise.State.SUCCEEDED, start(standsFor).state)
        assertEquals(1, builds.size)
        assertEquals(4, shown.size)
        assertNotNull(shown[3])
        // the configuration given another task while its task is built: no run of either
        build = {
            configuration.taskName = "another"
            mapOf("a_sum" to "/t/a_sum")
        }
        try {
            assertEquals(org.jetbrains.concurrency.Promise.State.SUCCEEDED, start().state)
            assertEquals(4, shown.size)
            assertEquals("The run configuration was given another task while a_sum was being started", told.last())
        } finally {
            configuration.taskName = "a_sum"
        }
        // a tester that knows of no programs given to it builds for itself: the run is started as it always was
        val cargo = File(root, "tester/src/cargo.rs")
        val source = cargo.readText()
        try {
            // (main.rs tells of the variable still: it is cargo.rs that reads it)
            cargo.writeText(source.replace("CHELPER_PROGRAMS", "CHELPER_OTHER"))
            assertTrue(File(root, "tester/src/main.rs").readText().contains("CHELPER_PROGRAMS"))
            val main = File(root, "tester/src/main.rs").readText()
            try {
                assertFalse(net.egork.chelper.rust.RustBuildRunner.takesPrograms(workspace))
                builds.clear()
                assertEquals(org.jetbrains.concurrency.Promise.State.SUCCEEDED, start().state)
                assertEquals(emptyList<List<String>>(), builds)
                assertEquals(5, shown.size)
                assertNull(shown[4])
            } finally {
                File(root, "tester/src/main.rs").writeText(main)
            }
        } finally {
            cargo.writeText(source)
        }
        assertTrue(net.egork.chelper.rust.RustBuildRunner.takesPrograms(workspace))
    }

    private fun refused(what: String, action: () -> Unit): String = try {
        action()
        fail(what)
        ""
    } catch (e: java.io.IOException) {
        e.message!!
    }

    /** A task is made whole or not at all, and what could not be done about its interactor is told. */
    fun testCreatingATaskLeavesNoHalfOfOne() {
        RustActions.configure(project, RustSettings(), true)
        val workspace = RustWorkspace.of(project)!!
        val manifest = File(root, "Cargo.toml").readText()

        // more tests than a task has: something else was sent
        val tests = (1..101).joinToString(",") { "{\"input\": \"$it\\n\", \"output\": \"\"}" }
        val many = task.replace(Regex("\"tests\": \\[.*?]"), "\"tests\": [$tests, \"not a test\"]")
        assertEquals("it has 101 tests: more than 100 is not a task", refused("101 tests") { RustTasks.create(workspace, RustTasks.parse(many)) })
        assertFalse(File(root, "tasks/a_sum").exists())
        assertEquals(manifest, File(root, "Cargo.toml").readText())

        // a template that is not there is found out before anything is made
        val cargo = File(root, "templates/Cargo.toml")
        val kept = cargo.readText()
        cargo.delete()
        assertEquals("templates/Cargo.toml not found", refused("no template") { RustTasks.create(workspace, RustTasks.parse(task)) })
        assertFalse(File(root, "tasks/a_sum").exists())
        assertEquals(manifest, File(root, "Cargo.toml").readText())
        // and what fails once the directory is there takes the directory away again
        cargo.writeText(kept)
        // a test that cannot be written, its file being in a directory that is not there
        val extension = workspace.settings.inputExtension
        workspace.settings.inputExtension = "/no/such/directory.in"
        try {
            refused("a test that cannot be written") { RustTasks.create(workspace, RustTasks.parse(task)) }
        } finally {
            workspace.settings.inputExtension = extension
        }
        assertFalse(File(root, "tasks/a_sum").exists())
        assertEquals(manifest, File(root, "Cargo.toml").readText())

        // the part of the interactor cannot be made: the task is there, as one with no interactor, and it is said
        val interactor = File(root, "templates/parts/interactor.rs")
        val template = interactor.readText()
        interactor.delete()
        val created = RustTasks.create(workspace, RustTasks.parse(task), RustTaskSettings.Interaction.CUSTOM)
        assertEquals("a_sum", created.task)
        assertFalse(created.existed)
        assertEquals(listOf("Could not create interactor.rs: <templates>/parts/interactor.rs not found"), created.problems)
        assertTrue(File(root, "tasks/a_sum/src/main.rs").isFile)
        assertTrue(File(root, "tasks/a_sum/task.json").readText().contains("\"interactive\": false"))
        assertEquals(RustTaskSettings.Interaction.NONE, RustTaskSettings.read(workspace, "a_sum").interaction)
        // the same of a task that is there: nothing of it is changed
        val before = File(root, "tasks/a_sum/task.json").readText()
        assertEquals(created.problems, RustTaskSettings.setInteraction(workspace, "a_sum", RustTaskSettings.Interaction.CUSTOM, ""))
        assertEquals(before, File(root, "tasks/a_sum/task.json").readText())
        // with the template there is nothing to tell
        interactor.writeText(template)
        val other = RustTasks.create(workspace, RustTasks.parse(task.replace("A. Sum", "B. Sum").replace("problem/A", "problem/B")),
            RustTaskSettings.Interaction.RUN_TWICE)
        assertEquals(emptyList<String>(), other.problems)
        assertTrue(File(root, "tasks/b_sum/src/bin/b_sum_run_twice.rs").isFile)
        assertEquals(emptyList<String>(), RustTasks.create(workspace, RustTasks.parse(task)).problems)
    }

    /** The lock of the tasks is the project's: it outlives the workspace object, which settings replace. */
    fun testOneLockForTheTasksOfAProject() {
        RustActions.configure(project, RustSettings(), true)
        val first = RustWorkspace.of(project)!!
        project.getService(RustWorkspace.Holder::class.java).forget()
        val second = RustWorkspace.of(project)!!
        assertNotSame(first, second)
        assertSame(first.tasksLock, second.tasksLock)
        assertSame(project.getService(RustWorkspace.Holder::class.java).tasksLock, second.tasksLock)
        // and so is the lock of the builds: every task writes its submission to the one file
        assertSame(first.buildLock, second.buildLock)
        assertSame(project.getService(RustWorkspace.Holder::class.java).buildLock, second.buildLock)
    }

    /** What was read of the settings before they were forgotten is not kept as the settings. */
    fun testALookThatLostToForgetIsNotKept() {
        RustActions.configure(project, RustSettings(), true)
        val holder = project.getService(RustWorkspace.Holder::class.java)
        val properties = File(root, "chelper.properties")
        assertEquals("archive", holder.workspace!!.settings.archiveDirectory)
        holder.forget()
        // the settings change, and are forgotten, right after the first look at them
        var looks = 0
        holder.detected = {
            if (++looks == 1) {
                properties.writeText(properties.readText() + "archiveDirectory=kept\n")
                holder.forget()
            }
        }
        try {
            assertEquals("the look that lost is taken again", "kept", holder.workspace!!.settings.archiveDirectory)
            assertEquals(2, looks)
            assertEquals("and what is kept is what is there", "kept", holder.workspace!!.settings.archiveDirectory)
            assertEquals(2, looks)
        } finally {
            holder.detected = null
        }
    }

    /** Edit Task: a part that was made, the one of the interactor among them, is opened to be written. */
    fun testEditTaskOpensThePartOfTheInteractor() {
        RustActions.configure(project, RustSettings(), true)
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(task))
        val settings = RustTaskSettings.read(workspace, "a_sum")
        assertEquals(emptySet<String>(), settings.create)
        settings.interaction = RustTaskSettings.Interaction.CUSTOM
        val editors = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project)
        fun open() = editors.openFiles.map { it.name }.sorted()
        fun settled(what: String, condition: () -> Boolean) {
            val end = System.currentTimeMillis() + 30000
            while (!condition()) {
                assertTrue("it did not happen: $what, with ${open()} open", System.currentTimeMillis() < end)
                com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
                Thread.sleep(20)
            }
        }
        // as the action does it: off the UI thread
        val application = com.intellij.openapi.application.ApplicationManager.getApplication()
        application.executeOnPooledThread { RustActions.writeSettings(workspace, "a_sum", settings) }
        settled("the interactor is open") { open() == listOf("a_sum_interactor.rs") }
        assertEquals(RustTaskSettings.Interaction.CUSTOM, RustTaskSettings.read(workspace, "a_sum").interaction)
        // another way, and a part asked for: the new parts are opened, the one that went is not
        val again = RustTaskSettings.read(workspace, "a_sum")
        again.interaction = RustTaskSettings.Interaction.RUN_TWICE
        again.create = setOf("checker")
        application.executeOnPooledThread { RustActions.writeSettings(workspace, "a_sum", again) }
        settled("the new parts are open") { open().containsAll(listOf("a_sum_checker.rs", "a_sum_run_twice.rs")) }
        assertFalse(File(root, "tasks/a_sum/src/bin/a_sum_interactor.rs").exists())
        editors.openFiles.forEach { editors.closeFile(it) }
    }

    /** What is archived of a task, and what is not: see the rules of RustTasks.archive. */
    fun testArchiveOfATaskWithAProgramOfTheSetters() {
        RustActions.configure(project, RustSettings(), true)
        File(root, "chelper.properties").appendText("enableUnitTests=true\ntestDirectory=algo_lib/tests\n")
        project.getService(RustWorkspace.Holder::class.java).forget()
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(task), RustTaskSettings.Interaction.EXTERNAL, "python3 judge.py {input}")
        val directory = File(root, "tasks/a_sum")
        assertTrue(File(directory, "task.json").readText().contains("\"externalInteractor\": \"python3 judge.py {input}\""))
        File(directory, "judge.py").writeText("import sys\r\nsys.exit(0)\r\n")
        File(directory, "data.bin").writeBytes(byteArrayOf(0, 13, 10, -1))
        // files that were one name of the archive with the part once: each has its own path now
        File(directory, "checker.rs").writeText("// not the checker\n")
        File(directory, "notes").mkdirs()
        File(directory, "notes/readme.txt").writeText("kept\n")
        File(directory, "judge/tools").mkdirs()
        File(directory, "judge/tools/judge.py").writeText("import sys\n")
        File(directory, "target/debug").mkdirs()
        File(directory, "target/debug/a_sum").writeText("built\n")
        File(directory, "run.out").writeText("left by a run\n")
        RustTaskSettings.createPart(workspace, "a_sum", "checker")
        val main = File(directory, "src/main.rs")
        File(directory, "src/checker.rs").writeText("pub fn check() {}\n")
        main.writeText("mod checker;\n${main.readText()}")

        RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS)
        assertFalse(directory.exists())
        val archive = File(root, "archive").walkTopDown().single { it.name == "a_sum.rs" && it.parentFile.name != "examples" }.parentFile
        fun tree(of: File) = of.walkTopDown().filter { it.isFile }.map { it.relativeTo(of).path.replace('\\', '/') }.sorted().toList()
        assertEquals(listOf("a_sum", "a_sum.json", "a_sum.rs"), archive.list()!!.sorted())
        assertEquals(listOf("checker.rs", "data.bin", "judge.py", "judge/tools/judge.py", "notes/readme.txt", "run.out",
            "src/bin/a_sum_checker.rs", "src/checker.rs"), tree(File(archive, "a_sum")))
        assertTrue(File(archive, "a_sum/src/bin/a_sum_checker.rs").readText().startsWith("// The checker of a_sum"))
        assertEquals("as it was, byte for byte", "import sys\r\nsys.exit(0)\r\n", File(archive, "a_sum/judge.py").readText())
        assertTrue(byteArrayOf(0, 13, 10, -1).contentEquals(File(archive, "a_sum/data.bin").readBytes()))
        val archived = RustTasks.parse(File(archive, "a_sum.json").readText())
        assertNull(archived.get("files"))
        // E5: the tester runs the command where the task is kept as a test: the files of the task that
        // are outside its sources are there, where they were
        assertEquals(listOf("checker.rs", "data.bin", "judge.py", "judge/tools/judge.py", "notes/readme.txt", "run.out", "task.json",
            "tests/1.ans", "tests/1.in"), tree(File(root, "algo_lib/tests/a_sum")))
        assertTrue(File(root, "algo_lib/examples/a_sum.rs").isFile && File(root, "algo_lib/examples/a_sum_checker.rs").isFile)

        // Restored, the files are back where they were
        val restored = RustTasks.restore(workspace, File(archive, "a_sum.rs").toPath())
        assertEquals("a_sum", restored.task)
        assertEquals(listOf("the task runs a program of its own as its interactor: python3 judge.py {input}"), restored.notices)
        assertEquals(listOf("Cargo.toml", "build.rs", "checker.rs", "data.bin", "judge.py", "judge/tools/judge.py", "notes/readme.txt",
            "run.out", "src/bin/a_sum_checker.rs", "src/checker.rs", "src/main.rs", "task.json", "tests/1.ans", "tests/1.in"), tree(directory))
        assertEquals("import sys\r\nsys.exit(0)\r\n", File(directory, "judge.py").readText())
        assertTrue(byteArrayOf(0, 13, 10, -1).contentEquals(File(directory, "data.bin").readBytes()))
        assertTrue(File(directory, "Cargo.toml").readText().contains("name = \"a_sum\""))
        val description = File(directory, "task.json").readText()
        assertFalse(description, description.contains("\"files\""))
        assertTrue(description, description.contains("\"externalInteractor\": \"python3 judge.py {input}\""))
        // archived with tests again it would be a second test of that name
        assertEquals("it cannot be archived with tests: there is a test called a_sum already. " +
            "Archive it without them", refused("a second test") { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS) })

        // the files of a task are archived whether it has a program of the setters or not
        assertEquals(emptyList<String>(), RustTaskSettings.setInteraction(workspace, "a_sum", RustTaskSettings.Interaction.NONE, ""))
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertTrue(File(archive, "a_sum/judge.py").isFile && File(archive, "a_sum/data.bin").isFile)
        assertFalse(File(root, "Cargo.toml").readText().contains("tasks/a_sum"))
        // and one with nothing but its solution has no directory in the archive
        assertEquals(emptyList<String>(), RustTasks.restore(workspace, File(archive, "a_sum.rs").toPath()).notices)
        for (gone in listOf("data.bin", "judge.py", "judge", "notes", "checker.rs", "run.out", "src/checker.rs", "src/bin")) {
            File(directory, gone).deleteRecursively()
        }
        RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION)
        assertEquals(listOf("a_sum.json", "a_sum.rs"), archive.list()!!.sorted())
    }

    /** E6: a task that was to be deleted and could not be is a task of the workspace still. */
    fun testATaskThatCannotBeDeletedIsAMemberStill() {
        RustActions.configure(project, RustSettings(), true)
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(task))
        // a directory nothing can be deleted from, where the machine has such
        val locked = File(root, "tasks/a_sum/locked")
        locked.mkdirs()
        File(locked, "file.txt").writeText("stays\n")
        locked.setWritable(false, false)
        try {
            val stays = try {
                java.nio.file.Files.delete(File(locked, "file.txt").toPath())
                false
            } catch (e: java.io.IOException) {
                true
            }
            if (missing("${javaClass.simpleName}.$name", if (stays) null else "a directory cannot be closed to deleting here", true)) {
                return
            }
            val manifest = File(root, "Cargo.toml").readText()
            refused("a file that cannot be deleted") { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.DELETE) }
            assertTrue(File(locked, "file.txt").isFile)
            assertEquals("its line is back", manifest, File(root, "Cargo.toml").readText())
        } finally {
            locked.setWritable(true, false)
        }
    }

    fun testProjectThatCargoMade() {
        // what `cargo init` leaves
        File(root, "Cargo.toml").writeText("[package]\nname = \"mine\"\nversion = \"0.1.0\"\nedition = \"2021\"\n\n[dependencies]\n")
        File(root, "src").mkdirs()
        File(root, "src/main.rs").writeText("fn main() {}\n")
        File(root, ".gitignore").writeText("/target\n")

        RustActions.configure(project, RustSettings(), true)

        val workspace = RustWorkspace.of(project)!!
        val manifest = File(root, "Cargo.toml").readText()
        assertTrue(manifest, manifest.startsWith("[package]\nname = \"mine\""))
        assertTrue(manifest, manifest.contains("[workspace]\nresolver = \"2\"\nmembers = [\n    \"algo_lib\",\n    \"main\",\n    \"tester\",\n]\n"))
        assertEquals("/target\n", File(root, ".gitignore").readText())
        RustTasks.create(workspace, RustTasks.parse(task))
        assertTrue(File(root, "Cargo.toml").readText().contains("members = [\n    \"tasks/a_sum\",\n    \"algo_lib\","))
    }

    fun testWorkspaceThatTasksCannotBeAddedTo() {
        File(root, "Cargo.toml").writeText("[workspace]\nmembers = [\"a\", \"b\"]\n")
        try {
            RustStarter.create(root.toPath(), RustSettings())
            fail("members on one line")
        } catch (e: java.io.IOException) {
            assertTrue(e.message, e.message!!.contains("members = ["))
        }
        assertFalse(File(root, "templates").exists())
        assertFalse(File(root, "tester").exists())
    }

    fun testOtherNamesAndLayouts() {
        val properties = java.util.Properties()
        properties.setProperty("templatesDirectory", "my/templates")
        properties.setProperty("defaultDirectory", "problems")
        val settings = RustSettings(properties)
        assertNull(RustStarter.layoutProblem(settings))
        RustStarter.create(root.toPath(), settings)
        val build = File(root, "my/templates/build.rs").readText()
        assertTrue(build, build.contains("build_new(true)"))
        // the submission is written to the file Submit names too, and a build that is asked for one runs this
        assertTrue(build, build.contains("cargo:rerun-if-env-changed=CHELPER_SUBMISSION") &&
            build.contains("std::env::var_os(\"CHELPER_SUBMISSION\")"))
        assertFalse(build, build.contains("\"../../templates/"))

        properties.setProperty("defaultDirectory", "problems/current")
        assertNotNull(RustStarter.layoutProblem(RustSettings(properties)))
        properties.setProperty("defaultDirectory", "tasks")
        properties.setProperty("outputFile", "out/main.rs")
        assertNotNull(RustStarter.layoutProblem(RustSettings(properties)))
    }

    /**
     * The memory limit of chelper.properties is a number written with digits, eight at most: anything else
     * is said, and is the default. The rule of the extension, isMemoryLimit of workspace.ts, with the cases
     * of its test.
     */
    fun testTheMemoryLimitIsANumberWrittenWithDigits() {
        fun settings(text: String?): RustSettings {
            val properties = java.util.Properties()
            text?.let { properties.setProperty("memoryLimit", it) }
            return RustSettings(properties, Language.CPP)
        }
        fun saved(): RustSettings = RustSettings(RustSettings.properties(root.toPath())!!)
        // what is a limit: it is read, saved and read again as it is
        for ((text, limit) in listOf(null to 16384L, "0" to 0L, "100" to 100L, " 256 " to 256L, "007" to 7L, "99999999" to 99999999L)) {
            val read = settings(text)
            assertEquals(text, limit, read.memoryLimit)
            assertEquals(text, emptyList<String>(), read.problems)
            read.save(root.toPath())
            assertEquals(text, limit.toString(), RustSettings.properties(root.toPath())!!.getProperty("memoryLimit"))
            assertEquals(text, limit, saved().memoryLimit)
            assertEquals(text, emptyList<String>(), saved().problems)
            assertEquals(text, Language.CPP, saved().language)
        }
        // what is none: the default, and it is said; saved, the file has the default
        // a no-break space is no white space to the testers, which take the limit for the default then
        for (text in listOf("", "abc", "-1", "+5", "1.5", "100000000", "1e3", "0x10", "1 000", "\uFF11\uFF12", "\u00A0100", "100\u00A0")) {
            val read = settings(text)
            assertEquals(text, 16384L, read.memoryLimit)
            assertEquals(text, listOf("memoryLimit is not a number of megabytes, 0 for no limit: $text"), read.problems)
            assertFalse(text, RustSettings.isMemoryLimit(text))
            read.save(root.toPath())
            assertEquals(text, 16384L, saved().memoryLimit)
            assertEquals(text, emptyList<String>(), saved().problems)
        }
        for (text in listOf("0", "100", " 12345678 ")) {
            assertTrue(text, RustSettings.isMemoryLimit(text))
        }
    }

    /** The dialog of the settings takes what the file may have as a memory limit, and nothing else. */
    fun testTheSettingsDialogTakesAMemoryLimitOnly() {
        val dialog = RustSettingsDialog(project, RustSettings())
        try {
            assertNull(dialog.problem())
            assertEquals(16384L, dialog.result().memoryLimit)
            for (text in listOf("0", "100", " 256 ", "99999999")) {
                dialog.fillMemory(text)
                assertNull(text, dialog.problem())
                assertEquals(text, text.trim().toLong(), dialog.result().memoryLimit)
                assertEquals(text, emptyList<String>(), dialog.result().problems)
            }
            for (text in listOf("", "abc", "-1", "+5", "1.5", "100000000")) {
                dialog.fillMemory(text)
                assertEquals(text, "A number of megabytes, 0 for no limit", dialog.problem())
            }
        } finally {
            dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE)
        }
    }

    /**
     * Settings that cannot be read are not written over when the settings are saved: the keys the file has
     * would be gone. The save fails and says so, and the file is as it was.
     */
    fun testSettingsThatCannotBeReadAreNotWrittenOver() {
        val file = File(root, "chelper.properties")
        // an escape that is no character: the file cannot be read as properties
        val text = "# mine\nlanguage=cpp\nother=a\\uZZZZ\nlast=kept\n"
        file.writeText(text)
        try {
            RustSettings(language = Language.CPP).save(root.toPath())
            fail("a file that cannot be read was written over")
        } catch (e: java.io.IOException) {
            assertTrue(e.message, e.message!!.startsWith("chelper.properties cannot be read (") &&
                e.message!!.endsWith("), so the settings were not saved and the file is as it was: make it a file that can be read, or delete it"))
        }
        assertEquals(text, file.readText())
        // one that can be read keeps what else it has
        file.writeText("language=cpp\nother=mine\n")
        RustSettings(language = Language.CPP).save(root.toPath())
        assertEquals("mine", RustSettings.properties(root.toPath())!!.getProperty("other"))
        assertEquals("16384", RustSettings.properties(root.toPath())!!.getProperty("memoryLimit"))
    }
}
