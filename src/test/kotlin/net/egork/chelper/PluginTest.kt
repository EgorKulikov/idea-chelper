package net.egork.chelper

import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ReadAction
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase
import net.egork.chelper.checkers.TokenChecker
import java.io.File
import net.egork.chelper.codegeneration.MainFileTemplate
import net.egork.chelper.codegeneration.SolutionGenerator
import net.egork.chelper.configurations.TaskConfigurationType
import net.egork.chelper.task.StreamConfiguration
import net.egork.chelper.task.Task
import net.egork.chelper.task.Test
import net.egork.chelper.task.TestType
import net.egork.chelper.util.TaskUtilities
import net.egork.chelper.util.Utilities

class PluginTest : LightJavaCodeInsightFixtureTestCase() {
    fun testPluginIsRegistered() {
        val actions = ActionManager.getInstance()
        for (id in listOf(
            "newTaskCustom", "editTests", "archiveTask", "deleteTask", "newTask", "copySource",
            "submitTask", "chelperListener", "stressTest", "editProjectProperties", "unarchiveTask", "editTask", "bulkAdd", "CHelper.Group",
            "updateProjectFiles", "loginToJudge",
        )) {
            assertNotNull("action $id", actions.getAction(id))
        }
        val type = ConfigurationTypeUtil.findConfigurationType(TaskConfigurationType::class.java)
        assertEquals("Task", type.id)
        assertEquals("Task", type.configurationFactories.single().id)
    }

    fun testTaskJsonKeepsUrl() {
        val task = sampleTask("TaskA", "main.TaskA").setUrl("https://codeforces.com/contest/1/problem/A")
            .setGenerator("main.TaskAGenerator")
        val json = TaskUtilities.mapper.writeValueAsString(task)
        val restored = TaskUtilities.mapper.readValue(json, Task::class.java)
        assertEquals(task.url, restored.url)
        assertEquals("main.TaskAGenerator", restored.generator)
        assertEquals("main.TaskAGenerator", restored.setTests(restored.tests).setUrl("x").generator)
        assertEquals("main.TaskA", restored.taskClass)
        // files written by older versions have no url
        val old = TaskUtilities.mapper.readValue(json.replace(Regex(",?\\s*\"url\"\\s*:\\s*\"[^\"]*\""), ""), Task::class.java)
        assertNull(old.url)
    }

    fun testSnippets() {
        val snippets = net.egork.chelper.codegeneration.Snippets.parse(
            "// a comment\n\n//=== single\nsolve(1);\n\n//=== main/file_in ===\ntry {\n    open();\n}\n\n\n//=== empty\n")
        assertEquals(mapOf("single" to "solve(1);", "main/file_in" to "try {\n    open();\n}", "empty" to ""), snippets)
        val fill = net.egork.chelper.codegeneration.Snippets::fill
        // alone on its line a placeholder gives its indentation to every line, and no value takes the line away
        assertEquals("a {\n    try {\n        open();\n    }\n}\n", fill("a {\n    %X%\n}\n", "X", snippets["main/file_in"]))
        assertEquals("a {\n}\n", fill("a {\n    %X%\n}\n", "X", null))
        assertEquals("a(solve(1);)", fill("a(%X%)", "X", "solve(1);"))
        assertEquals("a \$1 b\n", fill("%X%\n", "X", "a \$1 b"))
        val line = net.egork.chelper.codegeneration.Snippets::fillLine
        assertEquals("/**\n * @author me\n */", line("/**\n * @author %A%\n */", "A", "me"))
        assertEquals("/**\n */", line("/**\n * @author %A%\n */", "A", ""))
    }

    /**
     * What a task uses without calling it by name is kept: the constants of an enum that is only asked for
     * one by its name (valueOf) or for all of them (values), and the method of an interface that is
     * called with an argument of another type than it is declared with, an Integer for an int. The two
     * methods of the enum are the compiler's, and writing them out is what used to fail; the rest is what
     * two old reports were about, and is here so that it stays as it is.
     */
    fun testJavaInlinerKeepsWhatIsUsedIndirectly() {
        myFixture.addFileToProject(
            "lib/io/Reader.java", """
            package lib.io;
            public class Reader {
                private final java.util.Scanner scanner;
                public Reader(java.io.InputStream stream) { scanner = new java.util.Scanner(stream); }
                public String next() { return scanner.next(); }
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "lib/io/Writer.java", """
            package lib.io;
            public class Writer {
                private final java.io.PrintStream stream;
                public Writer(java.io.OutputStream stream) { this.stream = new java.io.PrintStream(stream); }
                public void printLine(int x) { stream.println(x); }
                public void close() { stream.close(); }
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "lib/misc/Level.java", """
            package lib.misc;
            public enum Level {
                low, middle, high
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "main/TaskE.java", """
            package main;
            import lib.io.Reader;
            import lib.io.Writer;
            import lib.misc.Level;
            public class TaskE {
                private interface Dfs {
                    void go(StringBuilder order, int vertex);
                }
                enum Days {
                    monday, tuesday, wednesday, thursday, friday, saturday, sunday
                }
                public void solve(int testNumber, Reader in, Writer out) {
                    int day = Days.valueOf(in.next()).ordinal() + 1 + Days.values().length - 7;
                    int level = Level.valueOf(in.next()).ordinal() + Level.values().length - 3;
                    StringBuilder order = new StringBuilder();
                    Dfs dfs = new Dfs() {
                        public void go(StringBuilder order, int vertex) {
                            order.append(vertex * 2);
                        }
                    };
                    Integer boxed = day;
                    dfs.go(order, boxed);
                    out.printLine(Integer.parseInt(order.toString()) + level);
                }
            }
            """.trimIndent()
        )
        Utilities.addProjectData(
            project,
            ProjectData(
                "lib.io.Reader", "lib.io.Writer", arrayOf("java.", "javax.", "com.sun."), "output", "", "archive",
                "main", "test", false, false, ProjectData.CURRENT_LIBRARY_VERSION, false, true, "java"
            )
        )
        val task = sampleTask("TaskE", "main.TaskE")
        val source = ReadAction.compute<String, RuntimeException> {
            val generator = SolutionGenerator(
                setOf("java.", "javax.", "com.sun."), SolutionGenerator.createMainClassTemplate(task, project), true,
                MainFileTemplate.getMethod(project, task.taskClass, "solve", "void", "int", task.inputClass, task.outputClass)
            )
            generator.createInlinedSource()
        }
        assertTrue(source, source.contains("wednesday"))
        assertTrue(source, source.contains("middle"))
        assertTrue(source, source.contains("void go(StringBuilder order, int vertex);"))
        // wednesday is the third day, high the level 2
        assertEquals("8", Programs.java(source, "Main", "wednesday high\n").trim())
    }

    /**
     * The check for integer overflow of a Java task, as a test run has it: the agent the JVM is given
     * rewrites the classes as they are loaded, whatever Java compiled them (this one, which is new), and
     * what does not fit throws; what fits, and what has no overflow, is computed as ever. Every operation
     * it rewrites is here, in a method, a lambda, a constructor, a method of an interface and another
     * class; so is what it leaves alone.
     */
    fun testIntegerOverflowIsDetected() {
        val source = """
            import java.util.function.Supplier;
            public class Main {
                record Pair(int first, long second) {}
                interface Shape {
                    default int twice(int side) {
                        return side * 2;
                    }
                }
                static class Inner implements Shape {
                    static int made = small * 3;
                    final int kept;
                    Inner(int start) {
                        kept = start + 1;
                    }
                }
                static int big = Integer.MAX_VALUE, least = Integer.MIN_VALUE, minus = -1, small = 7;
                static long huge = Long.MAX_VALUE, deep = Long.MIN_VALUE, back = -1;
                static double wide = 1e10, none = Double.NaN, edge = -2147483648.5, vast = 1e30;
                static float lofty = 1e10f, immense = 1e30f;
                @Override
                public int hashCode() {
                    return big * 31 + small;
                }
                static void say(String name, Supplier<Object> made) {
                    try {
                        System.out.println(name + " " + made.get());
                    } catch (ArithmeticException e) {
                        System.out.println(name + " ! " + e.getMessage());
                    }
                }
                static int counted() {
                    int i = big;
                    i++;
                    return i;
                }
                static int stepped() {
                    int i = big - 10;
                    i += 10;
                    return i;
                }
                static int lowered() {
                    int i = least;
                    i--;
                    return i;
                }
                static byte risen() {
                    byte b = 127;
                    b++;
                    return b;
                }
                // what a solution is made of: loops, a switch on words, what is done whatever happens
                static long usual(String[] words) {
                    long sum = 0;
                    for (int i = 0; i < 1000; i++) {
                        for (String word : words) {
                            try {
                                switch (word) {
                                    case "more":
                                        sum += i * 3L;
                                        break;
                                    case "less":
                                        sum -= i / 2;
                                        break;
                                    default:
                                        sum = -sum;
                                }
                            } finally {
                                sum++;
                            }
                        }
                    }
                    return sum % 1000000007;
                }
                public static void main(String[] args) {
                    say("add", () -> big + 1);
                    say("subtract", () -> least - 1);
                    say("multiply", () -> big * 2);
                    say("divide", () -> least / minus);
                    say("negate", () -> -least);
                    say("count", () -> counted());
                    say("step", () -> stepped());
                    say("lower", () -> lowered());
                    say("long add", () -> huge + 1);
                    say("long subtract", () -> deep - 1);
                    say("long multiply", () -> huge * 2);
                    say("long multiply down", () -> (huge / 2 + 1) * -2);
                    say("long divide", () -> deep / back);
                    say("long negate", () -> -deep);
                    say("to int", () -> (int) huge);
                    say("to byte", () -> (byte) (minus + 201));
                    say("to short", () -> (short) big);
                    say("to char", () -> (int) (char) minus);
                    say("fits a byte", () -> (byte) (small + 120) + (byte) (minus - 127));
                    say("past a byte", () -> (byte) (minus - 128));
                    say("fits a char", () -> (int) (char) (big / 32768));
                    say("past a char", () -> (int) (char) (big / 32768 + 1));
                    say("fits a short", () -> (short) (big / 65536) + (short) (least / 65536));
                    say("past a short", () -> (short) (least / 65536 - 1));
                    say("a byte that is counted up", () -> risen());
                    say("the middle of two", () -> (big + big) >>> 1);
                    say("double to int", () -> (int) wide);
                    say("nothing to int", () -> (int) none);
                    say("edge to int", () -> (int) edge);
                    say("double to long", () -> (long) vast);
                    say("float to int", () -> (int) lofty);
                    say("float to long", () -> (long) immense);
                    say("the last long of a double", () -> (long) -vast);
                    say("fits a long", () -> (long) (wide * 4e8) + (long) (lofty * 4e8f) + (int) (lofty / 5f));
                    say("fits", () -> (big - 1) / 2 * 2 - (int) (huge % 1000) + (long) minus * big);
                    say("fits narrowed", () -> -small + (byte) small + (short) small + (long) wide + (int) (lofty / 1e9f) + -back);
                    say("shift", () -> big << 1);
                    say("pair", () -> new Pair(big, huge).first() - 1 + switch (minus) { case -1 -> 1; default -> 0; });
                    say("hash", () -> new Main().hashCode());
                    say("of an interface", () -> new Inner(1).twice(big));
                    say("constructor", () -> new Inner(big).kept);
                    say("made at the start", () -> Inner.made);
                    say("as a solution does", () -> usual(new String[] {"more", "less", "other", "more"}));
                    say("another class", () -> lib.hash.Lib.tripled(huge));
                    say("a class in it", () -> lib.hash.Lib.In.tripled(huge));
                    say("a class beside it", () -> lib.Beside.tripled(huge));
                    say("the tester", () -> net.egork.chelper.util.Wrapping.tripled(huge));
                    say("beside the tester", () -> net.egork.chelper.mine.Mine.tripled(huge));
                    try {
                        Class.forName("AtTheStart");
                    } catch (ExceptionInInitializerError failed) {
                        System.out.println("at the start ! " + failed.getCause().getMessage());
                    } catch (ClassNotFoundException none) {
                        throw new IllegalStateException(none);
                    }
                    // a class of a loader that does not ask the one of the program sees no checks: it is left as it is
                    try (java.net.URLClassLoader apart = new java.net.URLClassLoader(new java.net.URL[] {
                            Main.class.getProtectionDomain().getCodeSource().getLocation()}, null)) {
                        System.out.println("of another loader " + apart.loadClass("lib.Beside").getMethod("tripled", long.class).invoke(null, huge));
                    } catch (Exception failed) {
                        throw new IllegalStateException(failed);
                    }
                    for (int i = 1; i <= 12; i++) {
                        try {
                            Class.forName("Future" + i);
                        } catch (Throwable refused) {
                            System.out.println("Future" + i + " is of no Java there is");
                        }
                    }
                }
            }
        """.trimIndent()
        fun tripling(place: String, name: String, inner: String = "") = "$place/$name.java" to "package ${place.replace('/', '.')};\n" +
            "public class $name {\n    public static long tripled(long x) {\n        return x * 3;\n    }\n$inner}\n"
        val others = mapOf(
            tripling("lib/hash", "Lib", "    public static class In {\n        public static long tripled(long x) {\n            return x * 3;\n        }\n    }\n"),
            tripling("lib", "Beside"), tripling("net/egork/chelper/util", "Wrapping"), tripling("net/egork/chelper/mine", "Mine"),
            "AtTheStart.java" to "public class AtTheStart {\n    static int made = Main.big + 1;\n}\n",
        ) + (1..12).associate { "Future$it.java" to "public class Future$it {\n}\n" } + mapOf(
            // an older copy of the library that reads classes, as a program may bring one: the agent has its own
            "org/objectweb/asm/ClassReader.java" to "package org.objectweb.asm;\npublic class ClassReader {\n" +
                "    public ClassReader(byte[] bytes) {\n        throw new IllegalArgumentException(\"another one\");\n    }\n}\n"
        )
        // twelve classes of a Java that is not there yet, which nothing reads
        val future: (File) -> Unit = { classes ->
            for (name in (1..12).map { "Future$it.class" }) {
                val bytes = File(classes, name).readBytes()
                bytes[6] = 0x7F
                bytes[7] = 0x7F
                File(classes, name).writeBytes(bytes)
            }
        }
        val plain = Programs.java(source, "Main", "", emptyList(), others, future)
        assertFalse(plain, plain.contains("!") || plain.contains("CHelper"))
        // what the usual program comes to, computed here as it is there
        var usual = 0L
        for (i in 0 until 1000) {
            for (word in listOf("more", "less", "other", "more")) {
                when (word) {
                    "more" -> usual += i * 3L
                    "less" -> usual -= i / 2
                    else -> usual = -usual
                }
                usual++
            }
        }
        usual %= 1000000007
        val agent = com.intellij.openapi.application.PathManager.getJarPathForClass(net.egork.chelper.overflow.Checked::class.java)
        assertNotNull(agent)
        // the licence of what it is built on goes with it
        java.util.zip.ZipFile(agent!!).use { jar ->
            assertTrue(jar.getEntry("META-INF/licences/ASM-LICENSE.txt").let { jar.getInputStream(it).readBytes() }
                .toString(Charsets.UTF_8).contains("Redistributions in binary form must reproduce"))
        }
        // as a test run is given it
        val checking = sampleTask("Main", "Main").let { Task(it.name, it.testType, it.input, it.output, it.tests, it.location, "", it.mainClass,
            it.taskClass, it.checkerClass, it.checkerParameters, it.testClasses, it.date, it.contestName, it.truncate, it.inputClass,
            it.outputClass, it.includeLocale, true) }
        // (and with every class looked over by the JVM as it is loaded: what is rewritten is still a class)
        val options = net.egork.chelper.configurations.TaskConfiguration.vmArguments(checking, agent, "") + "-Xverify:all"
        assertTrue("$options", options.contains("-javaagent:$agent"))
        val ran = Programs.java(source, "Main", "", options, others, future).trim().replace("\r\n", "\n").lines()
        val expected = """
            add ! int overflow: 2147483647 + 1
            subtract ! int overflow: -2147483648 - 1
            multiply ! int overflow: 2147483647 * 2
            divide ! int overflow: -2147483648 / -1
            negate ! int overflow: -(-2147483648)
            count ! int overflow: 2147483647 + 1
            step 2147483647
            lower ! int overflow: -2147483648 - 1
            long add ! long overflow: 9223372036854775807 + 1
            long subtract ! long overflow: -9223372036854775808 - 1
            long multiply ! long overflow: 9223372036854775807 * 2
            long multiply down -9223372036854775808
            long divide ! long overflow: -9223372036854775808 / -1
            long negate ! long overflow: -(-9223372036854775808)
            to int ! int overflow: (int) 9223372036854775807
            to byte ! byte overflow: (byte) 200
            to short ! short overflow: (short) 2147483647
            to char ! char overflow: (char) -1
            fits a byte -1
            past a byte ! byte overflow: (byte) -129
            fits a char 65535
            past a char ! char overflow: (char) 65536
            fits a short -1
            past a short ! short overflow: (short) -32769
            a byte that is counted up ! byte overflow: (byte) 128
            the middle of two ! int overflow: 2147483647 + 2147483647
            double to int ! int overflow: (int) 1.0E10
            nothing to int ! int overflow: (int) NaN
            edge to int -2147483648
            double to long ! long overflow: (long) 1.0E30
            float to int ! int overflow: (int) 1.0E10
            float to long ! long overflow: (long) 1.0E30
            the last long of a double ! long overflow: (long) -1.0E30
            fits a long FITS
            fits -808
            fits narrowed 10000000018
            shift -2
            pair 2147483647
            hash 2147483624
            of an interface ! int overflow: 2147483647 * 2
            constructor ! int overflow: 2147483647 + 1
            made at the start 21
            as a solution does USUAL
            another class ! long overflow: 9223372036854775807 * 3
            a class in it ! long overflow: 9223372036854775807 * 3
            a class beside it ! long overflow: 9223372036854775807 * 3
            the tester 9223372036854775805
            beside the tester ! long overflow: 9223372036854775807 * 3
            at the start ! int overflow: 2147483647 + 1
            of another loader 9223372036854775805
        """.trimIndent().lines().map { it.replace("USUAL", usual.toString()).replace("FITS", ((1e10 * 4e8).toLong() + (1e10f * 4e8f).toLong() + (1e10f / 5f).toInt()).toString()) } + (1..12).map { "Future$it is of no Java there is" }
        assertEquals(expected.joinToString("\n"), ran.filter { !it.startsWith("CHelper:") }.joinToString("\n"))
        // A class that is not checked is told of, the first ten one by one and the rest together: the one of
        // another loader, and those that could not be read. The rest is checked all the same
        val told = ran.filter { it.startsWith("CHelper:") }
        assertEquals("$told", 11, told.size)
        assertEquals("CHelper: integer overflow is not checked in lib.Beside: its class loader does not see the class that checks", told[0])
        for (number in 1..9) {
            assertTrue("$told", told[number].startsWith("CHelper: integer overflow is not checked in Future$number: "))
        }
        assertEquals("CHelper: integer overflow is not checked in other classes either", told[10])
        // What the settings of the project name is left alone, and only that: a package, with the classes
        // in its classes, and not what is beside it. The letters of a name are kept whatever they are
        assertTrue(net.egork.chelper.configurations.TaskConfiguration.vmArguments(checking, agent, " \u03b4\u03bf\u03ba. ,a b")
            .contains("-javaagent:$agent=\u03b4\u03bf\u03ba.,ab"))
        val leaving = net.egork.chelper.configurations.TaskConfiguration.vmArguments(checking, agent, " lib.hash. , no such; thing")
        assertTrue("$leaving", leaving.contains("-javaagent:$agent=lib.hash.,nosuchthing"))
        val left = Programs.java(source, "Main", "", leaving, others, future).trim().replace("\r\n", "\n").lines()
        assertEquals("CHelper: integer overflow is not checked in the classes whose names start with lib.hash., nosuchthing",
            left.first { it.startsWith("CHelper:") })
        assertEquals(expected.map {
            if (it.startsWith("another class") || it.startsWith("a class in it")) it.substringBefore(" !") + " 9223372036854775805" else it
        }.joinToString("\n"), left.filter { !it.startsWith("CHelper:") }.joinToString("\n"))
        // the setting itself, as the settings of a project are read
        val properties = java.util.Properties()
        assertEquals("", ProjectData(properties).overflowUnchecked)
        properties.setProperty("overflowUnchecked", " lib.hash.,lib.Random ")
        assertEquals("lib.hash.,lib.Random", ProjectData(properties).overflowUnchecked)
        assertEquals("lib.hash.,lib.Random", ProjectData(java.util.Properties()).copySubmitSettings(ProjectData(properties)).overflowUnchecked)
    }

    /**
     * A test run of a task as it is started: the tester with the agent where the task asks for the check, in
     * the debug build, and without it in the release build and for a Kotlin task. A test whose answer is
     * what wraps passes without the check and fails with it.
     */
    fun testATestRunChecksForOverflow() {
        val root = com.intellij.openapi.util.io.FileUtil.createTempDirectory("overflow", null)
        try {
            File(root, "lib/io").mkdirs()
            File(root, "main").mkdirs()
            File(root, "lib/io/Reader.java").writeText("package lib.io;\npublic class Reader {\n    private final java.util.Scanner scanner;\n" +
                "    public Reader(java.io.InputStream stream) {\n        scanner = new java.util.Scanner(stream);\n    }\n" +
                "    public int readInt() {\n        return scanner.nextInt();\n    }\n}\n")
            File(root, "lib/io/Writer.java").writeText("package lib.io;\npublic class Writer {\n    private final java.io.PrintWriter stream;\n" +
                "    public Writer(java.io.OutputStream stream) {\n        this.stream = new java.io.PrintWriter(stream);\n    }\n" +
                "    public Writer(java.io.Writer writer) {\n        this.stream = new java.io.PrintWriter(writer);\n    }\n" +
                "    public void printLine(int x) {\n        stream.println(x);\n    }\n    public void close() {\n        stream.close();\n    }\n}\n")
            File(root, "main/TaskO.java").writeText("package main;\nimport lib.io.Reader;\nimport lib.io.Writer;\npublic class TaskO {\n" +
                "    public void solve(int testNumber, Reader in, Writer out) {\n        out.printLine(in.readInt() + in.readInt());\n    }\n}\n")
            val sources = listOf("lib/io/Reader.java", "lib/io/Writer.java", "main/TaskO.java").map { File(root, it) }
            val plain = sampleTask("TaskO", "main.TaskO")
            fun task(failOnOverflow: Boolean) = Task(plain.name, plain.testType, plain.input, plain.output,
                arrayOf(Test("1 2\n", "3\n", 0), Test("2147483647 1\n", "-2147483648\n", 1)), plain.location, "", plain.mainClass,
                plain.taskClass, plain.checkerClass, plain.checkerParameters, plain.testClasses, plain.date, plain.contestName,
                plain.truncate, plain.inputClass, plain.outputClass, plain.includeLocale, failOnOverflow)
            fun run(task: Task, kotlin: Boolean): String {
                File(root, "main/TaskO.json").writeText(TaskUtilities.mapper.writeValueAsString(task))
                val parameters = com.intellij.execution.configurations.JavaParameters()
                net.egork.chelper.configurations.TaskConfiguration.launch(parameters, task, kotlin, "", null, false)
                assertEquals("net.egork.chelper.tester.NewTester", parameters.mainClass)
                assertEquals(!kotlin && task.failOnOverflow && !task.release,
                    parameters.vmParametersList.list.any { it.startsWith("-javaagent:") })
                return Programs.javaProject(sources, parameters.mainClass, parameters.programParametersList.list, root,
                    parameters.vmParametersList.list)
            }
            for ((unchecked, kotlin) in listOf(task(false) to false, task(true).setRelease(true) to false, task(true) to true)) {
                val passed = run(unchecked, kotlin)
                assertTrue(passed, passed.contains("All tests passed"))
            }
            // the first test passes, the second is the one that fails, for the overflow
            val failed = run(task(true), false).replace(Regex("\u001B\\[[0-9;]*m"), "")
            assertFalse(failed, failed.contains("All tests passed"))
            assertTrue(failed, failed.contains("int overflow: 2147483647 + 1"))
            assertTrue(failed, Regex("Test #1: *OK").containsMatchIn(failed))
            assertFalse(failed, Regex("Test #2: *OK").containsMatchIn(failed))
            // and with the classes of the task named as the settings of a project name them it is not checked
            File(root, "main/TaskO.json").writeText(TaskUtilities.mapper.writeValueAsString(task(true)))
            val named = com.intellij.execution.configurations.JavaParameters()
            net.egork.chelper.configurations.TaskConfiguration.launch(named, task(true), false, "main.", null, false)
            val left = Programs.javaProject(sources, named.mainClass, named.programParametersList.list, root, named.vmParametersList.list)
            assertTrue(left, left.contains("All tests passed"))
        } finally {
            root.deleteRecursively()
        }
    }

    /** Log In to a Judge puts the judge of the task that is selected first, of a Java or Kotlin task as well. */
    fun testTheJudgeOfTheSelectedTask() {
        Utilities.addProjectData(project, ProjectData("lib.io.Reader", "lib.io.Writer", arrayOf("java."), "output", "", "archive",
            "main", "test", false, false, ProjectData.CURRENT_LIBRARY_VERSION, false, true, "java"))
        assertEquals("submitter", net.egork.chelper.submit.LoginAction.jvmSubmitter(project))
        assertNull(net.egork.chelper.submit.LoginAction.selectedTaskUrl(project))
        val factory = ConfigurationTypeUtil.findConfigurationType(TaskConfigurationType::class.java).configurationFactories.single()
        val manager = com.intellij.execution.RunManager.getInstance(project)
        val settings = manager.createConfiguration(net.egork.chelper.configurations.TaskConfiguration("TaskA", project,
            sampleTask("TaskA", "main.TaskA").setUrl("https://www.codechef.com/problems/FLOW001"), factory), factory)
        manager.addConfiguration(settings)
        manager.selectedConfiguration = settings
        try {
            val url = net.egork.chelper.submit.LoginAction.selectedTaskUrl(project)
            assertEquals("https://www.codechef.com/problems/FLOW001", url)
            assertEquals("codechef", net.egork.chelper.submit.Judge.of(url)?.name)
        } finally {
            manager.removeConfiguration(settings)
        }
    }

    fun testJavaInliner() {
        myFixture.addFileToProject(
            "lib/io/Reader.java", """
            package lib.io;
            import java.io.InputStream;
            public class Reader {
                private final InputStream stream;
                public Reader(InputStream stream) { this.stream = stream; }
                public int readInt() { return Helper.parse(next()); }
                public int unused() { return 2; }
                public String next() {
                    try {
                        StringBuilder token = new StringBuilder();
                        int c = stream.read();
                        while (c == ' ' || c == '\n' || c == '\r') c = stream.read();
                        if (c == -1) throw new java.util.NoSuchElementException();
                        while (c != -1 && c != ' ' && c != '\n' && c != '\r') { token.append((char) c); c = stream.read(); }
                        return token.toString();
                    } catch (java.io.IOException e) {
                        throw new RuntimeException(e);
                    }
                }
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "lib/io/Helper.java", """
            package lib.io;
            public class Helper {
                public static int parse(String s) { return Integer.parseInt(s); }
                public static int neverCalled() { return 0; }
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "lib/io/Writer.java", """
            package lib.io;
            import java.io.OutputStream;
            public class Writer {
                private final java.io.PrintStream stream;
                public Writer(OutputStream stream) { this.stream = new java.io.PrintStream(stream); }
                public Writer(java.io.Writer w) { this.stream = null; }
                public void printLine(int x) { stream.println(x); }
                public void close() { stream.close(); }
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "main/TaskA.java", """
            package main;
            import lib.io.Reader;
            import lib.io.Writer;
            public class TaskA {
                int base = 1;
                { base = 2; }
                int scale = base * 10;
                public void solve(int testNumber, Reader in, Writer out) {
                    out.printLine(in.readInt() * scale);
                }
            }
            """.trimIndent()
        )
        Utilities.addProjectData(
            project,
            ProjectData(
                "lib.io.Reader", "lib.io.Writer", arrayOf("java.", "javax.", "com.sun."), "output", "", "archive",
                "main", "test", false, false, ProjectData.CURRENT_LIBRARY_VERSION, false, true, "java"
            )
        )
        val task = sampleTask("TaskA", "main.TaskA")
        val source = ReadAction.compute<String, RuntimeException> {
            val generator = SolutionGenerator(
                setOf("java.", "javax.", "com.sun."), SolutionGenerator.createMainClassTemplate(task, project), true,
                MainFileTemplate.getMethod(project, task.taskClass, "solve", "void", "int", task.inputClass, task.outputClass)
            )
            generator.createInlinedSource()
        }
        assertTrue(source, source.contains("public class Main"))
        assertTrue(source, source.contains("static class TaskA"))
        assertTrue(source, source.contains("static class Helper"))
        assertTrue(source, source.contains("readInt"))
        assertTrue(source, source.contains("parse"))
        assertFalse(source, source.contains("unused"))
        assertFalse(source, source.contains("neverCalled"))
        assertFalse(source, source.contains("import lib."))

        // the names of the files of a task go in in one pass: one that reads like a placeholder stays what it is
        val named = Task(
            "TaskA", TestType.SINGLE, StreamConfiguration(StreamConfiguration.StreamType.CUSTOM, "%OutputFile%"),
            StreamConfiguration(StreamConfiguration.StreamType.CUSTOM, "out\"put.txt"), arrayOfNulls<Test>(0),
            "main", "", "Main", "main.TaskA", TokenChecker::class.java.canonicalName, "", arrayOfNulls<String>(0),
            "2026.12.05", "Test", true, "lib.io.Reader", "lib.io.Writer", false, false
        )
        val template = ReadAction.compute<String, RuntimeException> { SolutionGenerator.createMainClassTemplate(named, project).apply() }
        assertTrue(template, template.contains("new java.io.FileInputStream(\"%OutputFile%\")"))
        assertTrue(template, template.contains("new java.io.FileOutputStream(\"out\\\"put.txt\")"))

        // the full path used when a task is run: file written to the output directory and reformatted
        TaskUtilities.createSourceFile(task, project)
        val main = net.egork.chelper.util.FileUtilities.getFile(project, "output/Main.java")
        assertNotNull("generated submission", main)
        val written = String(main!!.contentsToByteArray())
        assertTrue(written, written.contains("public class Main"))
        assertTrue(written, written.contains("solver.solve(1, in, out);"))
        // it compiles on its own and works; fields and initializer blocks keep their order (scale is 20)
        assertEquals("60", Programs.java(written, "Main", "3\n").trim())

        // a task with a run method reads its test cases itself, whatever the test type says
        myFixture.addFileToProject(
            "main/TaskB.java", """
            package main;
            import lib.io.Reader;
            import lib.io.Writer;
            public class TaskB {
                public void solve(int testNumber, Reader in, Writer out) {
                    out.printLine(in.readInt() + testNumber);
                }
                public void run(Reader in, Writer out) {
                    int count = Integer.parseInt(in.next());
                    for (int i = 1; i <= count; i++) solve(i, in, out);
                }
            }
            """.trimIndent()
        )
        assertTrue(TaskUtilities.createSourceFile(sampleTask("TaskB", "main.TaskB"), project))
        val withRun = String(net.egork.chelper.util.FileUtilities.getFile(project, "output/Main.java")!!.contentsToByteArray())
        assertTrue(withRun, withRun.contains("solver.run(in, out);"))
        assertEquals(listOf("11", "22"), Programs.java(withRun, "Main", "2\n10 20\n").trim().lines().map { it.trim() })

        // a task with nothing to call leaves no submission behind, in particular not the previous one
        myFixture.addFileToProject("main/TaskC.java", "package main;\npublic class TaskC {}\n")
        assertFalse(TaskUtilities.createSourceFile(sampleTask("TaskC", "main.TaskC"), project))
        assertNull(net.egork.chelper.util.FileUtilities.getFile(project, "output/Main.java"))
    }

    fun testCompetitiveCompanionPayload() {
        // what the extension posts for https://codeforces.com/problemset/problem/954/G
        val payload = """{"name":"G. Castle Defense","group":"Codeforces - Educational Codeforces Round 40 (Rated for Div. 2)",
            "url":"https://codeforces.com/problemset/problem/954/G","interactive":false,"memoryLimit":256,"timeLimit":1500,
            "tests":[{"input":"5 0 6\n5 4 3 4 9\n","output":"5\n"},{"input":"4 2 0\n1 2 3 4\n","output":"6\n"}],
            "testType":"single","input":{"type":"stdin"},"output":{"type":"stdout"},
            "languages":{"java":{"mainClass":"Main","taskClass":"GCastleDefense"}},
            "batch":{"id":"123e67c8-03c6-44a4-a3f9-5918533f9fb2","size":1}}"""
        val parser = net.egork.chelper.parser.JSONParser()
        val task = parser.parse(payload).single()
        assertEquals("G. Castle Defense", task.name)
        assertEquals("Codeforces - Educational Codeforces Round 40 (Rated for Div. 2)", task.contestName)
        assertEquals("https://codeforces.com/problemset/problem/954/G", task.url)
        assertEquals("GCastleDefense", task.taskClass)
        assertEquals("Main", task.mainClass)
        assertEquals(TestType.SINGLE, task.testType)
        assertEquals(listOf("5 0 6\n5 4 3 4 9\n", "4 2 0\n1 2 3 4\n"), task.tests.map { it.input })
        assertEquals("6\n", task.tests[1].output)
        assertFalse(task.interactive)

        // what comes over the port is not trusted: names that are not identifiers and addresses that
        // are not web addresses are dropped, interactive tasks are marked as such
        val hostile = payload.replace("\"GCastleDefense\"", "\"../../Evil\"")
            .replace("\"mainClass\":\"Main\"", "\"mainClass\":\"Main { static { } } class X\"")
            .replace("https://codeforces.com/problemset/problem/954/G", "file:///etc/passwd")
            .replace("\"interactive\":false", "\"interactive\":true")
        val careful = parser.parse(hostile).single()
        assertNull(careful.taskClass)
        assertEquals("Main", careful.mainClass)
        assertNull(careful.url)
        assertTrue(careful.interactive)

        // The name of a file a task reads or writes is a name and nothing more, as for the other
        // languages: with one that is not, the task reads and writes the standard streams.
        fun streams(input: String, output: String) = parser.parse(payload
            .replace("\"input\":{\"type\":\"stdin\"}", "\"input\":$input")
            .replace("\"output\":{\"type\":\"stdout\"}", "\"output\":$output")).single()
        val files = streams("{\"type\":\"file\",\"fileName\":\"input.txt\"}", "{\"type\":\"file\",\"fileName\":\"out put.txt\"}")
        assertEquals(StreamConfiguration.StreamType.CUSTOM, files.input.type)
        assertEquals("input.txt", files.input.fileName)
        assertEquals(StreamConfiguration.StreamType.CUSTOM, files.output.type)
        assertEquals("out put.txt", files.output.fileName)
        for (name in listOf("../input.txt", "a/b.txt", "a\\\\b.txt", "C:input.txt", "..", ".", " ", "")) {
            val elsewhere = streams("{\"type\":\"file\",\"fileName\":\"$name\"}", "{\"type\":\"file\",\"fileName\":\"$name\"}")
            assertEquals(name, StreamConfiguration.StreamType.STANDARD, elsewhere.input.type)
            assertEquals(name, StreamConfiguration.StreamType.STANDARD, elsewhere.output.type)
        }
        val unnamed = streams("{\"type\":\"file\"}", "{\"type\":\"file\",\"fileName\":7}")
        assertEquals(StreamConfiguration.StreamType.STANDARD, unnamed.input.type)
        assertEquals(StreamConfiguration.StreamType.CUSTOM, unnamed.output.type)
        assertEquals("7", unnamed.output.fileName)
        assertEquals("net.egork.chelper.tester.StdinInteractor", careful.interactor)

        assertTrue(parser.parse("not json").isEmpty())
        assertTrue(parser.parse("{\"name\": \"x\"}").isEmpty())
    }

    fun testDebugAndReleaseBuilds() {
        val debug = sampleTask("TaskA", "main.TaskA")
        assertFalse("a task is run in the debug build to begin with", debug.release)
        val release = debug.setRelease(true)
        // the build is kept in the task file, and by whatever else changes the task
        val restored = TaskUtilities.mapper.readValue(TaskUtilities.mapper.writeValueAsString(release), Task::class.java)
        assertTrue(restored.release)
        assertTrue(restored.setTests(restored.tests).setUrl("x").setGenerator(null).release)
        val old = TaskUtilities.mapper.readValue(
            TaskUtilities.mapper.writeValueAsString(release).replace(Regex(",?\\s*\"release\"\\s*:\\s*true"), ""), Task::class.java)
        assertFalse("files written by older versions have no build", old.release)

        // the debug build checks what the judge does not; the arguments of the task come last and can undo it
        val common = listOf("-Dchelper.colors=true", "-XX:-OmitStackTraceInFastThrow")
        fun arguments(task: Task, agent: String?) = net.egork.chelper.configurations.TaskConfiguration.vmArguments(task, agent, "")
        fun with(vmArgs: String, failOnOverflow: Boolean) = Task(debug.name, debug.testType, debug.input, debug.output, debug.tests,
            debug.location, vmArgs, debug.mainClass, debug.taskClass, debug.checkerClass, debug.checkerParameters, debug.testClasses,
            debug.date, debug.contestName, debug.truncate, debug.inputClass, debug.outputClass, debug.includeLocale, failOnOverflow)
        assertEquals(common + "-ea", arguments(debug, "agent.jar"))
        assertEquals(common + listOf("-ea", "-javaagent:agent.jar"),
            arguments(with("", true), "agent.jar"))
        assertEquals("a Kotlin task has no overflow detection", common + "-ea", arguments(with("", true), null))
        assertEquals(common, arguments(with("", true).setRelease(true), "agent.jar"))
        assertEquals(common + listOf("-ea", "-Xmx64M", "-da"), arguments(with("-Xmx64M  -da", false), "agent.jar"))

        // the toolbar switch is about the selected task
        assertNull(BuildMode.isRelease(project))
        val factory = ConfigurationTypeUtil.findConfigurationType(TaskConfigurationType::class.java).configurationFactories.single()
        val manager = com.intellij.execution.RunManager.getInstance(project)
        val settings = manager.createConfiguration(
            net.egork.chelper.configurations.TaskConfiguration("TaskA", project, debug, factory), factory)
        manager.addConfiguration(settings)
        manager.selectedConfiguration = settings
        try {
            assertEquals(false, BuildMode.isRelease(project))
            assertNull(BuildMode.setRelease(project, true))
            assertEquals(true, BuildMode.isRelease(project))
            assertTrue((settings.configuration as net.egork.chelper.configurations.TaskConfiguration).configuration.release)
        } finally {
            manager.removeConfiguration(settings)
        }
    }

    fun testRunIsShownAsTests() {
        val file = myFixture.addFileToProject("main/TaskA.java", "package main;\npublic class TaskA {}\n")
        val factory = ConfigurationTypeUtil.findConfigurationType(TaskConfigurationType::class.java).configurationFactories.single()
        val configuration = net.egork.chelper.configurations.TaskConfiguration("TaskA", project, sampleTask("TaskA", "main.TaskA"), factory)
        val properties = net.egork.chelper.configurations.TaskTestConsoleProperties(
            configuration, com.intellij.execution.executors.DefaultRunExecutor.getRunExecutorInstance()
        )
        // an interactive task with no interactor reads what is typed in the console
        assertTrue(properties.isEditable)
        val handler = com.intellij.execution.process.NopProcessHandler()
        val console = com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
            .createAndAttachConsole("CHelper", handler, properties) as com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
        handler.startNotify()
        // what the tester really prints for a passing, a failing and a switched off test
        val directory = java.nio.file.Files.createTempDirectory("chelper-tree").toFile()
        val printed = java.io.ByteArrayOutputStream()
        val console0 = System.out
        try {
            val taskFile = java.io.File(directory, "task.json")
            net.egork.chelper.task.TaskFiles.save(taskFile, Task(
                "TaskA", TestType.SINGLE, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD,
                arrayOf(Test("1\n1 2\n", "3\n"), Test("1\n1 2\n", "4\n"), Test("1\n1 2\n", "3\n", 2, false)),
                "src/" + directory.name, "", "Main", net.egork.chelper.runtime.SumTask::class.java.name,
                TokenChecker::class.java.canonicalName, "", arrayOfNulls<String>(0), null, "", true,
                net.egork.chelper.runtime.Reader::class.java.name, net.egork.chelper.runtime.Printer::class.java.name,
                false, false
            ))
            System.setOut(java.io.PrintStream(printed, true))
            assertFalse(net.egork.chelper.tester.NewTester.test(taskFile.path))
        } finally {
            System.setOut(console0)
            directory.deleteRecursively()
        }
        val output = printed.toString().lines()
        assertTrue(printed.toString(), output.any { it.startsWith("##teamcity[testStarted name='Test #1'") })
        for (line in output) {
            handler.notifyTextAvailable(line + "\n", com.intellij.execution.process.ProcessOutputTypes.STDOUT)
        }
        handler.destroyProcess()
        com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        val root = console.resultsViewer.testsRootNode
        val tests = root.allTests.filter { it.isLeaf && it !== root }
        assertEquals(listOf("Test #1", "Test #2", "Test #3"), tests.map { it.name })
        assertTrue(tests[0].isPassed)
        assertTrue(tests[1].isDefect)
        assertTrue(tests[2].isIgnored)
        val failed = tests.filter { it.isDefect && !it.isIgnored }
        assertEquals(listOf("Test #2"), failed.map { it.name })
        // rerunning failed tests and running one test from the tree go by these indices
        assertEquals(listOf(1), net.egork.chelper.configurations.TaskTestConsoleProperties.indices(failed).toList())
        // a test that is switched off was not run and cannot be picked
        assertEquals(listOf(0, 1), net.egork.chelper.configurations.TaskTestConsoleProperties.indices(tests).toList())

        val location = tests[1].getLocation(project, com.intellij.psi.search.GlobalSearchScope.allScope(project))
        assertTrue(location is net.egork.chelper.configurations.TaskTestConsoleProperties.TestLocation)
        location as net.egork.chelper.configurations.TaskTestConsoleProperties.TestLocation
        assertEquals(1, location.index)
        assertEquals(file.virtualFile, location.psiElement.virtualFile)
        assertNotNull(properties.createRerunFailedTestsAction(console))
        com.intellij.openapi.util.Disposer.dispose(console)
    }

    private fun sampleTask(name: String, taskClass: String) = Task(
        name, TestType.SINGLE, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD, arrayOfNulls<Test>(0),
        "main", "", "Main", taskClass, TokenChecker::class.java.canonicalName, "", arrayOfNulls<String>(0),
        "2026.12.05", "Test", true, "lib.io.Reader", "lib.io.Writer", false, false
    )
}
