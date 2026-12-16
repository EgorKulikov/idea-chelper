package net.egork.chelper

import junit.framework.TestCase
import net.egork.chelper.rust.Language
import net.egork.chelper.rust.RustSettings
import net.egork.chelper.rust.RustStarter
import java.io.File
import java.nio.file.Files

/**
 * Update Project Files: a project keeps the tester and the templates it was set up with, and a newer
 * plugin replaces those of them that nobody changed.
 */
class StarterUpdateTest : TestCase() {
    private lateinit var root: File

    override fun setUp() {
        root = Files.createTempDirectory("chelper-starter").toFile()
    }

    override fun tearDown() {
        root.deleteRecursively()
    }

    private fun settings(language: Language = Language.RUST, templates: String = "templates"): RustSettings =
        RustSettings(language = language).also { it.templatesDirectory = templates }

    private fun names(items: List<RustStarter.Item>): List<String> = items.map { it.file }.sorted()

    /**
     * Every file a project is given today is in starter/history.txt: a project that is set up now is
     * known, when the file is changed later, to have a version that nobody changed.
     */
    fun testWhatIsGivenTodayIsWrittenDown() {
        val missing = ArrayList<String>()
        for (language in Language.values()) {
            for (file in RustStarter.files(language)) {
                val text = javaClass.getResourceAsStream("/starter/${language.id}/$file")!!.use { String(it.readAllBytes(), Charsets.UTF_8) }
                if (!RustStarter.wasGiven(language, file, text)) {
                    val digest = java.security.MessageDigest.getInstance("SHA-256")
                        .digest(text.replace("\r\n", "\n").toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
                    missing.add("${language.id}/$file $digest")
                }
            }
        }
        assertTrue("a starter file was changed: add to src/main/resources/starter/history.txt\n" + missing.joinToString("\n"), missing.isEmpty())
    }

    /** A project that was set up just now has nothing to update, whatever its language and wherever its templates are. */
    fun testANewProjectIsAsItIsGivenToday() {
        for (language in Language.values()) {
            for (templates in listOf("templates", "my/own")) {
                val directory = File(root, "${language.id}-${templates.replace('/', '-')}").also { it.mkdirs() }
                val settings = settings(language, templates)
                RustStarter.create(directory.toPath(), settings)
                val outdated = RustStarter.outdated(directory.toPath(), settings)
                assertTrue("$language $templates: ${names(outdated.stale)} ${names(outdated.added)} ${names(outdated.changed)}", outdated.isEmpty)
                assertEquals(emptyList<String>(), RustStarter.update(directory.toPath(), settings))
            }
        }
        assertFalse(RustStarter.version(Language.RUST) == RustStarter.version(Language.CPP))
    }

    fun testFilesNobodyChangedAreReplacedAndTheOthersStay() {
        val settings = settings()
        RustStarter.create(root.toPath(), settings)
        // what an earlier version gave: the tests know two such texts
        val given = { _: String, text: String -> text == "// old\n" || text == "// older\n" }
        val today = { file: String -> javaClass.getResourceAsStream("/starter/rust/$file")!!.use { String(it.readAllBytes(), Charsets.UTF_8) } }

        // a file of the tester as it was given, with the line ends of Windows, and one the tester has since
        File(root, "tester/src/test_set.rs").writeText("// old\r\n")
        File(root, "tester/src/serve.rs").delete()
        // a template as it was given, and one that was changed
        File(root, "templates/parts/stress.rs").writeText("// older\n")
        File(root, "templates/main.rs").appendText("// mine\n")
        // the file the submission is written to, and the manifest, are the project's
        File(root, "main/src/main.rs").writeText("fn main() { /* a submission */ }\n")
        File(root, "Cargo.toml").appendText("# mine\n")
        File(root, ".gitignore").appendText("mine\n")
        var outdated = RustStarter.outdated(root.toPath(), settings, given)
        assertEquals(listOf("templates/parts/stress.rs", "tester/src/test_set.rs"), names(outdated.stale))
        assertEquals(listOf("tester/src/serve.rs"), names(outdated.added))
        assertEquals(listOf("templates/main.rs"), names(outdated.changed))
        assertTrue(outdated.hasUpdates)
        assertEquals(today("templates/main.rs"), outdated.changed.single().text)
        assertEquals(File(root, "templates/main.rs").toPath(), outdated.changed.single().target)

        assertEquals(listOf("templates/parts/stress.rs", "tester/src/serve.rs", "tester/src/test_set.rs"), RustStarter.update(root.toPath(), settings, given).sorted())
        assertEquals(today("tester/src/test_set.rs"), File(root, "tester/src/test_set.rs").readText())
        assertEquals(today("tester/src/serve.rs"), File(root, "tester/src/serve.rs").readText())
        assertEquals(today("templates/parts/stress.rs"), File(root, "templates/parts/stress.rs").readText())
        assertTrue(File(root, "templates/main.rs").readText().endsWith("// mine\n"))
        assertEquals("fn main() { /* a submission */ }\n", File(root, "main/src/main.rs").readText())
        outdated = RustStarter.outdated(root.toPath(), settings, given)
        assertFalse(outdated.hasUpdates)
        assertEquals(listOf("templates/main.rs"), names(outdated.changed))

        // a crate one file of which was changed is not updated in part: what fits the changed file stays with it
        File(root, "tester/src/task.rs").appendText("// mine\n")
        File(root, "tester/src/test_set.rs").writeText("// old\n")
        File(root, "tester/src/serve.rs").delete()
        outdated = RustStarter.outdated(root.toPath(), settings, given)
        assertFalse(outdated.hasUpdates)
        assertEquals(listOf("templates/main.rs", "tester/src/task.rs", "tester/src/test_set.rs"), names(outdated.changed))
        assertEquals(emptyList<String>(), RustStarter.update(root.toPath(), settings, given))
        assertEquals("// old\n", File(root, "tester/src/test_set.rs").readText())
        assertFalse(File(root, "tester/src/serve.rs").exists())

        // a crate the project does not have is not the business of an update
        File(root, "algo_lib").deleteRecursively()
        assertTrue(names(RustStarter.outdated(root.toPath(), settings, given).added).none { it.startsWith("algo_lib/") })

        // the line ends of a file that is as it is given today are not a change
        File(root, "templates/main.rs").writeText(today("templates/main.rs").replace("\n", "\r\n"))
        assertEquals(listOf("tester/src/task.rs", "tester/src/test_set.rs"), names(RustStarter.outdated(root.toPath(), settings, given).changed))
    }

    /** The tools of a C++ project and the CMakeLists.txt that uses them are updated together. */
    fun testTheToolsOfAProjectAreOneGroup() {
        val settings = settings(Language.CPP)
        RustStarter.create(root.toPath(), settings)
        val given = { _: String, text: String -> text == "// old\n" }
        // a project of before tools/serve.cpp was there: it comes with the files that use it
        File(root, "tools/tester.cpp").writeText("// old\n")
        File(root, "CMakeLists.txt").writeText("// old\n")
        File(root, "tools/serve.cpp").delete()
        val before = RustStarter.outdated(root.toPath(), settings, given)
        assertEquals(listOf("CMakeLists.txt", "tools/tester.cpp"), names(before.stale))
        assertEquals(listOf("tools/serve.cpp"), names(before.added))
        assertEquals(listOf("CMakeLists.txt", "tools/serve.cpp", "tools/tester.cpp"),
            RustStarter.update(root.toPath(), settings, given).sorted())
        assertTrue(File(root, "tools/serve.cpp").readText().contains("CHELPER_SERVE"))
        assertFalse(RustStarter.outdated(root.toPath(), settings, given).hasUpdates)
        File(root, "tools/tester.cpp").writeText("// old\n")
        assertEquals(listOf("tools/tester.cpp"), names(RustStarter.outdated(root.toPath(), settings, given).stale))
        File(root, "CMakeLists.txt").appendText("# mine\n")
        val outdated = RustStarter.outdated(root.toPath(), settings, given)
        assertFalse(outdated.hasUpdates)
        assertEquals(listOf("CMakeLists.txt", "tools/tester.cpp"), names(outdated.changed))
    }

    /** A version that was really given once is known: the stress template of 5.1.4, before programs were asked for many tests. */
    fun testAnEarlierVersionIsKnown() {
        val before = listOf(
            "// The stress set of \$TASK: prints a test. Stress Test starts it with the number of the test, 1, 2,",
            "// 3, ..., and runs the solution on what it printed until a test fails; that test is then kept with",
            "// the tests of the task. The answers come from \$TASK_brute.rs, if the task has one; without it a",
            "// test fails if the solution crashes, runs out of time, or its checker says so.",
            "#![allow(unused_variables, unused_mut, unused_imports)]",
            "",
            "use algo_lib::io::output::Output;",
            "use rand::rngs::StdRng;",
            "use rand::{Rng, SeedableRng};",
            "",
            "fn main() {",
            "    let number: u64 = std::env::args().nth(1).map_or(1, |number| number.parse().unwrap());",
            "    let mut random = StdRng::seed_from_u64(number);",
            "    let mut out = Output::new(Box::new(std::io::stdout()));",
            "    // let n = random.random_range(1..=10);",
            "    // out.println(n);",
            "",
            "    out.flush();",
            "}"
        ).joinToString("\n") + "\n"
        assertTrue(RustStarter.wasGiven(Language.RUST, "templates/parts/stress.rs", before))
        assertTrue(RustStarter.wasGiven(Language.RUST, "templates/parts/stress.rs", before.replace("\n", "\r\n")))
        assertFalse(RustStarter.wasGiven(Language.RUST, "templates/parts/stress.rs", before + "// mine\n"))
        assertFalse(RustStarter.wasGiven(Language.RUST, "templates/parts/brute.rs", before))
        val settings = settings()
        RustStarter.create(root.toPath(), settings)
        File(root, "templates/parts/stress.rs").writeText(before)
        val outdated = RustStarter.outdated(root.toPath(), settings)
        assertEquals(listOf("templates/parts/stress.rs"), names(outdated.stale))
        assertTrue(outdated.added.isEmpty() && outdated.changed.isEmpty())
        assertEquals(listOf("templates/parts/stress.rs"), RustStarter.update(root.toPath(), settings))
        assertTrue(File(root, "templates/parts/stress.rs").readText().contains("CHELPER_SERVE"))
    }
}
