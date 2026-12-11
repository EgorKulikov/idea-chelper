package net.egork.chelper.codegeneration;

import java.util.Map;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.notification.NotificationType;
import net.egork.chelper.util.Messenger;
import net.egork.chelper.ProjectData;
import net.egork.chelper.task.Task;
import net.egork.chelper.task.TestType;
import net.egork.chelper.task.Test;
import net.egork.chelper.util.ExecuteUtils;
import net.egork.chelper.util.FileUtilities;
import net.egork.chelper.util.TaskUtilities;
import net.egork.chelper.util.Utilities;

import javax.swing.*;
import java.util.Arrays;

/**
 * @author Egor Kulikov (kulikov@devexperts.com)
 */
public class CodeGenerationUtilities {
    public static final String DEFAULT_TEMPLATE = "TaskClass.template";
    public static final String KOTLIN_TEMPLATE = "TaskClassKotlin.template";

    public static String createCheckerStub(String location, String name, Project project, Task task) {
        PsiDirectory directory = FileUtilities.getPsiDirectory(project, location);
        String inputClass = task.inputClass;
        String inputClassShort = inputClass.substring(inputClass.lastIndexOf('.') + 1);
        String outputClass = task.outputClass;
        String outputClassShort = outputClass.substring(outputClass.lastIndexOf('.') + 1);
        String packageName = FileUtilities.getPackage(directory);
        String template = createCheckerClassTemplateIfNeeded(project);
        return new Template(template).apply("package", packageName, "InputClass", inputClassShort, "InputClassFQN",
                inputClass, "OutputClass", outputClassShort, "OutputClassFQN", outputClass, "CheckerClass", name);
    }

    public static String createInteractorStub(String location, String name, Project project, Task task) {
        PsiDirectory directory = FileUtilities.getPsiDirectory(project, location);
        String inputClass = task.inputClass;
        String inputClassShort = inputClass.substring(inputClass.lastIndexOf('.') + 1);
        String outputClass = task.outputClass;
        String outputClassShort = outputClass.substring(outputClass.lastIndexOf('.') + 1);
        String packageName = FileUtilities.getPackage(directory);
        String template = createInteractorClassTemplateIfNeeded(project);
        return new Template(template).apply("package", packageName, "InputClass", inputClassShort, "InputClassFQN",
                inputClass, "OutputClass", outputClassShort, "OutputClassFQN", outputClass, "InteractorClass", name);
    }

    /** The source of a new interactor of a "run twice" task: one that comes written, see its template. */
    public static String createRunTwiceStub(String location, String name, Project project) {
        String packageName = FileUtilities.getPackage(FileUtilities.getPsiDirectory(project, location));
        return new Template(createRunTwiceClassTemplateIfNeeded(project)).apply("package", packageName,
                "InteractorClass", name);
    }

    public static String createStub(Task task, String location, String name, Project project) {
        PsiDirectory directory = FileUtilities.getPsiDirectory(project, location);
        String inputClass = task.inputClass;
        String inputClassShort = inputClass.substring(inputClass.lastIndexOf('.') + 1);
        String outputClass = task.outputClass;
        String outputClassShort = outputClass.substring(outputClass.lastIndexOf('.') + 1);
        String packageName = FileUtilities.getPackage(directory);
        String template;
        if (Utilities.getData(project).isKotlin()) {
            String templateName = task.template == null || DEFAULT_TEMPLATE.equals(task.template) ? KOTLIN_TEMPLATE : task.template;
            template = createKotlinTaskClassTemplateIfNeeded(project, templateName);
        } else {
            template = createTaskClassTemplateIfNeeded(project, task.template);
        }
        boolean kotlin = Utilities.getData(project).isKotlin();
        // Run and TestType first: what Run expands to has no placeholders
        // Run and TestType first: what Run expands to has no placeholders
        template = Snippets.fill(template, "Run", runBody(project, task.testType, kotlin));
        return new Template(template).apply("TestType", task.testType.name(),
                "package", packageName, "InputClass", inputClassShort, "InputClassFQN",
                inputClass, "OutputClass", outputClassShort, "OutputClassFQN", outputClass, "TaskClass", name);
    }

    /**
     * What %Run% in a task template becomes: the body of the run method for the test type the task is
     * created with, a piece of the snippets file. The pieces of the plugin only need next() from the input
     * class.
     */
    static String runBody(Project project, TestType testType, boolean kotlin) {
        Map<String, String> snippets = Snippets.of(project, kotlin);
        switch (testType) {
            case MULTI_NUMBER:
                return snippets.get("multi_number");
            case MULTI_EOF:
                return snippets.get("multi_eof");
            default:
                return snippets.get("single");
        }
    }

    /** The text of a template of the project, or of the plugin's when the project has none; nothing is written. */
    public static String templateText(Project project, String name) {
        VirtualFile file = templateFile(project, name);
        String text = file == null ? null : FileUtilities.readTextFile(file);
        return text != null ? text.replace("\r\n", "\n") : bundledTemplate(name);
    }

    public static String bundledTemplate(String name) {
        return defaultTemplate(name);
    }

    /** The templates that are not asked for by a method of their own: the main file, the pieces, the unit test. */
    public static void createCommonTemplatesIfNeeded(Project project) {
        boolean kotlin = isKotlin(project);
        for (String name : kotlin ? new String[]{"MainKotlin.template", Snippets.KOTLIN, "UnitTestKotlin.template"}
                : new String[]{"Main.template", Snippets.JAVA, "UnitTest.template"}) {
            if (templateFile(project, name) == null) {
                writeTemplate(project, name, defaultTemplate(name));
            }
        }
    }

    public static String createTaskClassTemplateIfNeeded(Project project, String templateName) {
        VirtualFile file = templateFile(project, templateName == null ? "TaskClass.template" : templateName);
        String result = null;
        if (file != null) {
            result = FileUtilities.readTextFile(file);
        }
        if (result == null && templateName != null) {
            file = templateFile(project, "TaskClass.template");
            if (file != null) {
                result = FileUtilities.readTextFile(file);
            }
        }
        if (result != null) {
            return result;
        }
        String template = "package %package%;\n" +
                "\n" +
                "import %InputClassFQN%;\n" +
                "import %OutputClassFQN%;\n" +
                "import java.io.InputStream;\n" +
                "import java.io.OutputStream;\n" +
                "\n" +
                "public class %TaskClass% {\n" +
                "    public void solve(int testNumber, %InputClass% in, %OutputClass% out) {\n" +
                "    }\n" +
                "\n" +
                "    // What the task reads with and prints with is made here, and nowhere else.\n" +
                "    public void run(InputStream input, OutputStream output) {\n" +
                "        %InputClass% in = new %InputClass%(input);\n" +
                "        %OutputClass% out = new %OutputClass%(output);\n" +
                "        try {\n" +
                "            %Run%\n" +
                "        } finally {\n" +
                "            out.close();\n" +
                "        }\n" +
                "    }\n" +
                "}\n";
        writeTemplate(project, "TaskClass.template", template);
        return template;
    }

    /**
     * @return source of a new stress test generator, in the language of the project
     */
    public static String createGeneratorStub(String location, String name, Project project) {
        String packageName = FileUtilities.getPackage(FileUtilities.getPsiDirectory(project, location));
        String template;
        if (isKotlin(project)) {
            template = kotlinTemplate(project, "TestGeneratorClassKotlin.template", defaultTemplate("TestGeneratorClassKotlin.template"));
        } else {
            String fileName = "TestGeneratorClass.template";
            VirtualFile file = templateFile(project, fileName);
            template = file == null ? null : FileUtilities.readTextFile(file);
            if (template == null) {
                template = "package %package%;\n" +
                        "\n" +
                        "import net.egork.chelper.task.Test;\n" +
                        "import net.egork.chelper.tester.TestGenerator;\n" +
                        "\n" +
                        "import java.util.Random;\n" +
                        "\n" +
                        "public class %GeneratorClass% implements TestGenerator {\n" +
                        "    private final Random random = new Random(239);\n" +
                        "\n" +
                        "    // called with 0, 1, 2, ... until the solution fails; the failing test is added to the task\n" +
                        "    public Test generate(int iteration) {\n" +
                        "        StringBuilder input = new StringBuilder();\n" +
                        "        // the expected output may be null: then only crashes and the checker's verdict count\n" +
                        "        return new Test(input.toString(), null);\n" +
                        "    }\n" +
                        "}\n";
                writeTemplate(project, fileName, template);
            }
        }
        String inputClass = Utilities.getData(project).inputClass;
        String outputClass = Utilities.getData(project).outputClass;
        return new Template(template).apply("package", packageName, "GeneratorClass", name,
                "InputClassFQN", inputClass, "OutputClassFQN", outputClass,
                "InputClass", getSimpleName(inputClass), "OutputClass", getSimpleName(outputClass));
    }

    private static boolean isKotlin(Project project) {
        return Utilities.getData(project) != null && Utilities.getData(project).isKotlin();
    }

    /**
     * @return a template shipped with the plugin
     */
    /** Where the templates of a project live, next to chelper.properties. */
    public static final String TEMPLATES_DIRECTORY = "templates";

    private static final String[] TEMPLATE_NAMES = {
            "TaskClass.template", "TaskClassKotlin.template", "CheckerClass.template", "CheckerClassKotlin.template",
            "TestCaseClass.template", "TestCaseClassKotlin.template", "TestGeneratorClass.template",
            "TestGeneratorClassKotlin.template", "InteractorClass.template", "InteractorClassKotlin.template",
            "RunTwiceClass.template", "RunTwiceClassKotlin.template"
    };

    /**
     * @return the template with the given name: from the templates directory, or, for a name that is a
     * path or a project that still has its templates in the root, as the name says
     */
    public static VirtualFile templateFile(Project project, String name) {
        if (name == null) {
            return null;
        }
        VirtualFile file = FileUtilities.getFile(project, TEMPLATES_DIRECTORY + "/" + name);
        return file != null ? file : FileUtilities.getFile(project, name);
    }

    private static void writeTemplate(Project project, String name, String text) {
        VirtualFile directory = FileUtilities.createDirectoryIfMissing(project, TEMPLATES_DIRECTORY);
        if (directory != null) {
            FileUtilities.writeTextFile(directory, name, text);
        }
    }

    /**
     * Templates used to sit in the root of the project; they are moved to the templates directory once.
     */
    public static void moveTemplatesToTheirDirectory(final Project project) {
        final VirtualFile root = ProjectUtil.guessProjectDir(project);
        if (root == null) {
            return;
        }
        boolean any = false;
        for (String name : TEMPLATE_NAMES) {
            any |= root.findChild(name) != null;
        }
        if (!any) {
            return;
        }
        final VirtualFile directory = FileUtilities.createDirectoryIfMissing(project, TEMPLATES_DIRECTORY);
        if (directory == null) {
            return;
        }
        ExecuteUtils.executeStrictWriteActionAndWait(new Runnable() {
            public void run() {
                for (String name : TEMPLATE_NAMES) {
                    VirtualFile file = root.findChild(name);
                    if (file == null || directory.findChild(name) != null) {
                        continue;
                    }
                    try {
                        file.move(this, directory);
                    } catch (java.io.IOException ignored) {
                        // stays where it is and is still found there
                    }
                }
            }
        });
    }

    private static String defaultTemplate(String name) {
        try (java.io.InputStream stream = CodeGenerationUtilities.class.getResourceAsStream("/templates/" + name)) {
            if (stream == null) {
                throw new IllegalStateException("Missing template " + name);
            }
            return new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The template of the project, written with the text of the plugin's if the project has none. */
    private static String kotlinTemplate(Project project, String fileName, String defaultText) {
        VirtualFile file = templateFile(project, fileName);
        String text = file == null ? null : FileUtilities.readTextFile(file);
        if (text != null) {
            return text;
        }
        writeTemplate(project, fileName, defaultText);
        return defaultText;
    }

    public static String createKotlinTaskClassTemplateIfNeeded(Project project, String templateName) {
        VirtualFile file = templateFile(project, templateName);
        String result = file == null ? null : FileUtilities.readTextFile(file);
        if (result == null && !KOTLIN_TEMPLATE.equals(templateName)) {
            file = templateFile(project, KOTLIN_TEMPLATE);
            result = file == null ? null : FileUtilities.readTextFile(file);
        }
        if (result != null) {
            return result;
        }
        String template = "package %package%\n" +
                "\n" +
                "import %InputClassFQN%\n" +
                "import %OutputClassFQN%\n" +
                "import java.io.InputStream\n" +
                "import java.io.OutputStream\n" +
                "\n" +
                "class %TaskClass% {\n" +
                "    fun solve(testNumber: Int, inp: %InputClass%, out: %OutputClass%) {\n" +
                "    }\n" +
                "\n" +
                "    // What the task reads with and prints with is made here, and nowhere else.\n" +
                "    fun run(input: InputStream, output: OutputStream) {\n" +
                "        val inp = %InputClass%(input)\n" +
                "        val out = %OutputClass%(output)\n" +
                "        try {\n" +
                "            %Run%\n" +
                "        } finally {\n" +
                "            out.close()\n" +
                "        }\n" +
                "    }\n" +
                "}\n";
        writeTemplate(project, KOTLIN_TEMPLATE, template);
        return template;
    }

    public static String createCheckerClassTemplateIfNeeded(Project project) {
        if (isKotlin(project)) {
            return kotlinTemplate(project, "CheckerClassKotlin.template", defaultTemplate("CheckerClassKotlin.template"));
        }
        VirtualFile file = templateFile(project, "CheckerClass.template");
        if (file != null) {
            return FileUtilities.readTextFile(file);
        }
        String template = "package %package%;\n" +
                "\n" +
                "import net.egork.chelper.tester.Verdict;\n" +
                "import net.egork.chelper.checkers.Checker;\n" +
                "\n" +
                "public class %CheckerClass% implements Checker {\n" +
                "    public %CheckerClass%(String parameters) {\n" +
                "    }\n" +
                "\n" +
                "    public Verdict check(String input, String expectedOutput, String actualOutput) {\n" +
                "        return Verdict.UNDECIDED;\n" +
                "    }\n" +
                "}\n";
        writeTemplate(project, "CheckerClass.template", template);
        return template;
    }

    public static String createInteractorClassTemplateIfNeeded(Project project) {
        if (isKotlin(project)) {
            return kotlinTemplate(project, "InteractorClassKotlin.template", defaultTemplate("InteractorClassKotlin.template"));
        }
        VirtualFile file = templateFile(project, "InteractorClass.template");
        if (file != null) {
            return FileUtilities.readTextFile(file);
        }
        String template = defaultTemplate("InteractorClass.template");
        writeTemplate(project, "InteractorClass.template", template);
        return template;
    }

    public static String createRunTwiceClassTemplateIfNeeded(Project project) {
        String name = isKotlin(project) ? "RunTwiceClassKotlin.template" : "RunTwiceClass.template";
        return kotlinTemplate(project, name, defaultTemplate(name));
    }

    public static String createTestCaseClassTemplateIfNeeded(Project project) {
        if (isKotlin(project)) {
            return kotlinTemplate(project, "TestCaseClassKotlin.template", defaultTemplate("TestCaseClassKotlin.template"));
        }
        VirtualFile file = templateFile(project, "TestCaseClass.template");
        if (file != null) {
            return FileUtilities.readTextFile(file);
        }
        String template = "package %package%;\n" +
                "\n" +
                "import net.egork.chelper.task.Test;\n" +
                "import net.egork.chelper.tester.TestCase;\n" +
                "\n" +
                "import java.util.Collection;\n" +
                "import java.util.Collections;\n" +
                "\n" +
                "public class %TestCaseClass% {\n" +
                "    @TestCase\n" +
                "    public Collection<Test> createTests() {\n" +
                "        return Collections.emptyList();\n" +
                "    }\n" +
                "}\n";
        writeTemplate(project, "TestCaseClass.template", template);
        return template;
    }



    /**
     * Turns a task that has a directory of its own into a test of the library: its sources, in a package
     * of their own, its settings and all its tests go to the test directory of the project, together
     * with a test class that runs the tester on them. The tests can then be thinned out by deleting
     * their files.
     *
     * @return the directory of the test, or null, after telling the user, if it could not be created
     */
    public static java.io.File createUnitTestFromDirectory(Task task, final Project project) {
        ProjectData data = Utilities.getData(project);
        java.io.File source = FileUtilities.ioFile(project, task.location);
        String oldPackage = FileUtilities.getPackage(FileUtilities.getPsiDirectory(project, task.location));
        if (source == null || !source.isDirectory() || oldPackage == null) {
            Messenger.publishMessage("The directory of task " + Messenger.escape(task.name) + " was not found",
                    NotificationType.ERROR);
            return null;
        }
        String originalPath = data.testDirectory + "/on" + canonize(firstPart(task.date), false) + "/on"
                + canonize(task.date, false) + "_" + canonize(task.contestName, false) + "/" + source.getName();
        String path = originalPath;
        int index = 0;
        while (FileUtilities.getFile(project, path) != null) {
            path = originalPath + (index++);
        }
        if (FileUtilities.createDirectoryIfMissing(project, path) == null) {
            Messenger.publishMessage("Cannot create " + Messenger.escape(path), NotificationType.ERROR);
            return null;
        }
        String newPackage = FileUtilities.getPackage(FileUtilities.getPsiDirectory(project, path));
        java.io.File target = FileUtilities.ioFile(project, path);
        if (newPackage == null || newPackage.isEmpty() || target == null) {
            Messenger.publishMessage("The test directory (" + Messenger.escape(data.testDirectory) + ") should be a "
                    + "source root of the project, or inside one", NotificationType.ERROR);
            if (target != null) {
                com.intellij.openapi.util.io.FileUtil.delete(target);
            }
            return null;
        }
        // copying the files is plain file work: off the UI thread, behind a progress window
        final String testPath = path;
        final Task original = task;
        // which of the two it is depends on the sources of the task
        final String javaUnitTest = templateText(project, "UnitTest.template");
        final String kotlinUnitTest = templateText(project, "UnitTestKotlin.template");
        com.intellij.openapi.util.ThrowableComputable<Boolean, java.io.IOException> copying = () -> {
            Task task1 = original;
                // the sources of the task, those in its sub-directories included, move to the new package
                java.util.List<String> sources = new java.util.ArrayList<String>();
                collectSources(source, "", sources);
                boolean kotlin = false;
                java.util.Set<String> taken = new java.util.HashSet<String>();
                for (String relative : sources) {
                    kotlin |= relative.endsWith(".kt");
                    if (relative.indexOf('/') == -1) {
                        taken.add(relative.substring(0, relative.lastIndexOf('.')));
                    }
                    String text = net.egork.chelper.task.TaskFiles.read(new java.io.File(source, relative));
                    java.io.File copy = new java.io.File(target, relative);
                    java.nio.file.Files.createDirectories(copy.getParentFile().toPath());
                    net.egork.chelper.task.TaskFiles.write(copy, movePackage(text, oldPackage, newPackage,
                            relative.endsWith(".java")));
                }
                if (task1.externalInteractor != null) {
                    // the program of the problem setters is run in the directory of the task, and so are
                    // the files it is made of: whatever else the task has there goes with it
                    copyOtherFiles(source, target);
                }
                Test[] tests = new Test[task1.tests.length];
                for (int i = 0; i < tests.length; i++) {
                    tests[i] = task1.tests[i].setActive(true);
                }
                String[] testClasses = new String[task1.testClasses.length];
                for (int i = 0; i < testClasses.length; i++) {
                    testClasses[i] = moveClass(task1.testClasses[i], oldPackage, newPackage);
                }
                Task moved = task1.setTests(tests).setLocation(testPath)
                        .setTaskClass(moveClass(task1.taskClass, oldPackage, newPackage))
                        .setCheckerClass(moveClass(task1.checkerClass, oldPackage, newPackage))
                        .setInteractor(moveClass(task1.interactor, oldPackage, newPackage))
                        .setGenerator(moveClass(task1.generator, oldPackage, newPackage))
                        .setTestClasses(testClasses);
                net.egork.chelper.task.TaskFiles.save(new java.io.File(target, net.egork.chelper.task.TaskFiles.TASK_FILE), moved);
                String taskFile = testPath + "/" + net.egork.chelper.task.TaskFiles.TASK_FILE;
                // a name no source of the task has
                String testName = getSimpleName(task1.taskClass) + "Test";
                for (int i = 2; taken.contains(testName); i++) {
                    testName = getSimpleName(task1.taskClass) + "Test" + i;
                }
                String taskFileLiteral = com.intellij.openapi.util.text.StringUtil.escapeStringCharacters(taskFile);
                String template = kotlin ? kotlinUnitTest : javaUnitTest;
                String literal = kotlin ? taskFileLiteral.replace("$", "\\$") : taskFileLiteral;
                net.egork.chelper.task.TaskFiles.write(new java.io.File(target, testName + (kotlin ? ".kt" : ".java")),
                        new Template(template).apply("package", newPackage, "TestClass", testName, "TaskFile", literal));
            return true;
        };
        try {
            if (ApplicationManager.getApplication().isDispatchThread()) {
                com.intellij.openapi.progress.ProgressManager.getInstance().runProcessWithProgressSynchronously(
                        copying, "Keeping " + task.name + " as a Test", false, project);
            } else {
                copying.compute();
            }
        } catch (java.io.IOException e) {
            // nothing half-written stays behind
            com.intellij.openapi.util.io.FileUtil.delete(target);
            Messenger.publishMessage("Could not create the test for " + Messenger.escape(task.name) + ": "
                    + Messenger.escape(e.getMessage()), NotificationType.ERROR);
            return null;
        }
        FileUtilities.refresh(target);
        return target;
    }

    /** Source files under a directory, as paths relative to it; the tests of the task are not sources. */
    private static void collectSources(java.io.File directory, String prefix, java.util.List<String> result) {
        java.io.File[] files = directory.listFiles();
        if (files == null) {
            return;
        }
        java.util.Arrays.sort(files);
        for (java.io.File file : files) {
            String name = file.getName();
            if (file.isDirectory()) {
                if (!(prefix.isEmpty() && net.egork.chelper.task.TaskFiles.TESTS_DIRECTORY.equals(name))) {
                    collectSources(file, prefix + name + "/", result);
                }
            } else if (name.endsWith(".kt") || name.endsWith(".java")) {
                result.add(prefix + name);
            }
        }
    }

    /**
     * Copies what a task directory has besides its sources, its settings and its tests, which are written
     * anew: the files of a program that is run there.
     */
    private static void copyOtherFiles(java.io.File source, java.io.File target) throws java.io.IOException {
        java.io.File[] files = source.listFiles();
        if (files == null) {
            return;
        }
        for (java.io.File file : files) {
            String name = file.getName();
            if (file.isDirectory()) {
                if (!net.egork.chelper.task.TaskFiles.TESTS_DIRECTORY.equals(name)) {
                    com.intellij.openapi.util.io.FileUtil.copyDir(file, new java.io.File(target, name),
                            child -> child.isDirectory() || !isSource(child.getName()));
                }
            } else if (!isSource(name) && !net.egork.chelper.task.TaskFiles.TASK_FILE.equals(name)) {
                com.intellij.openapi.util.io.FileUtil.copy(file, new java.io.File(target, name));
                if (file.canExecute()) {
                    new java.io.File(target, name).setExecutable(true);
                }
            }
        }
    }

    private static boolean isSource(String name) {
        return name.endsWith(".kt") || name.endsWith(".java");
    }

    /** A class of the task's own package, or of one below it, moves with the task; any other stays. */
    private static String moveClass(String fqn, String oldPackage, String newPackage) {
        if (fqn != null && !oldPackage.isEmpty() && fqn.startsWith(oldPackage + ".")) {
            return newPackage + fqn.substring(oldPackage.length());
        }
        return fqn;
    }

    /**
     * The source with its package moved: the declaration, which may name a sub-package, and every other
     * mention of the old package as a package (not as the tail of a longer name).
     */
    private static String movePackage(String source, String oldPackage, String newPackage, boolean isJava) {
        if (oldPackage.isEmpty()) {
            String declaration = "package " + newPackage + (isJava ? ";" : "");
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("(?m)^[ \\t]*package[ \\t]+[\\w.]+[ \\t]*;?").matcher(source);
            return matcher.find() ? source : declaration + "\n\n" + source;
        }
        return source.replaceAll("(?<![\\w.])" + java.util.regex.Pattern.quote(oldPackage) + "(?![\\w])",
                java.util.regex.Matcher.quoteReplacement(newPackage));
    }

    /**
     * The same for a task from before tasks had directories of their own (Java only).
     */
    public static void createUnitTest(Task task, final Project project) {
        Test[] tests = task.tests;
        for (int i = 0, testsLength = tests.length; i < testsLength; i++)
            tests[i] = tests[i].setActive(true);
        String path = Utilities.getData(project).testDirectory + "/on" + canonize(firstPart(task.date), false) + "/on" + canonize(task.date, false) + "_" + canonize(task.contestName, false) + "/" +
                canonize(task.name, true);
        task = task.setTests(tests);
        String originalPath = path;
        int index = 0;
        while (FileUtilities.getFile(project, path) != null)
            path = originalPath + (index++);
        final VirtualFile directory = FileUtilities.createDirectoryIfMissing(project, path);
        final String packageName = FileUtilities.getPackage(FileUtilities.getPsiDirectory(project, path));
        if (packageName == null) {
            JOptionPane.showMessageDialog(null, "testDirectory should be under project source");
            return;
        }
        PsiElement main = JavaPsiFacade.getInstance(project).findClass(task.taskClass, GlobalSearchScope.allScope(project));
        VirtualFile mainFile = main == null ? null : main.getContainingFile() == null ? null : main.getContainingFile().getVirtualFile();
        String mainContent = FileUtilities.readTextFile(mainFile);
        mainContent = changePackage(mainContent, packageName);
        String taskClassSimple = getSimpleName(task.taskClass);
        FileUtilities.writeTextFile(directory, taskClassSimple + ".java", mainContent);
        task = task.setTaskClass(packageName + "." + taskClassSimple);
        PsiElement checker = JavaPsiFacade.getInstance(project).findClass(task.checkerClass, GlobalSearchScope.allScope(project));
        VirtualFile checkerFile = checker == null ? null : checker.getContainingFile() == null ? null : checker.getContainingFile().getVirtualFile();
        if (checkerFile != null && mainFile != null && checkerFile.getParent().equals(mainFile.getParent())) {
            String checkerContent = FileUtilities.readTextFile(checkerFile);
            checkerContent = changePackage(checkerContent, packageName);
            String checkerClassSimple = getSimpleName(task.checkerClass);
            FileUtilities.writeTextFile(directory, checkerClassSimple + ".java", checkerContent);
            task = task.setCheckerClass(packageName + "." + checkerClassSimple);
        }
        PsiElement interactor = task.interactor == null ? null : JavaPsiFacade.getInstance(project).findClass(task.interactor, GlobalSearchScope.allScope(project));
        VirtualFile interactorFile = interactor == null ? null : interactor.getContainingFile() == null ? null : interactor.getContainingFile().getVirtualFile();
        if (interactorFile != null && mainFile != null && interactorFile.getParent().equals(mainFile.getParent())) {
            String interactorContent = FileUtilities.readTextFile(interactorFile);
            interactorContent = changePackage(interactorContent, packageName);
            String interactorClassSimple = getSimpleName(task.interactor);
            FileUtilities.writeTextFile(directory, interactorClassSimple + ".java", interactorContent);
            task = task.setInteractor(packageName + "." + interactorClassSimple);
        }
        String[] testClasses = Arrays.copyOf(task.testClasses, task.testClasses.length);
        for (int i = 0; i < testClasses.length; i++) {
            PsiElement test = JavaPsiFacade.getInstance(project).findClass(task.testClasses[i], GlobalSearchScope.allScope(project));
            VirtualFile testFile = test == null ? null : test.getContainingFile() == null ? null : test.getContainingFile().getVirtualFile();
            String testContent = FileUtilities.readTextFile(testFile);
            testContent = changePackage(testContent, packageName);
            String testClassSimple = getSimpleName(testClasses[i]);
            FileUtilities.writeTextFile(directory, testClassSimple + ".java", testContent);
            testClasses[i] = packageName + "." + testClassSimple;
        }
        task = task.setTestClasses(testClasses);
        final Task finalTask = task;
        ApplicationManager.getApplication().runWriteAction(new Runnable() {
            public void run() {
                String taskFileName = TaskUtilities.getTaskFileName(finalTask.name);
                FileUtilities.saveConfiguration(taskFileName, finalTask, directory);
                VirtualFile taskFile = directory.findChild(taskFileName);
                String taskFilePath = FileUtilities.getRelativePath(ProjectUtil.guessProjectDir(project), taskFile);
                String tester = generateTester(taskFilePath);
                tester = changePackage(tester, packageName);
                FileUtilities.writeTextFile(directory, "Main.java", tester);
            }
        });
    }

    private static String canonize(String token, boolean firstIsLetter) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < token.length(); i++) {
            if (firstIsLetter && i == 0 && Character.isDigit(token.charAt(0))) {
                result.append('_');
            }
            if (Character.isLetterOrDigit(token.charAt(i)) && token.charAt(i) < 128) {
                result.append(token.charAt(i));
            } else {
                result.append('_');
            }
        }
        return result.toString();
    }


    private static String firstPart(String date) {
        int position = date.indexOf('.');
        if (position != -1) {
            position = date.indexOf('.', position + 1);
        }
        if (position != -1) {
            return date.substring(0, position);
        }
        return date;
    }


    private static String generateTester(String taskPath) {
        StringBuilder builder = new StringBuilder();
        builder.append("import net.egork.chelper.tester.NewTester;\n\n");
        builder.append("import org.junit.Assert;\n");
        builder.append("import org.junit.Test;\n\n");
        builder.append("public class Main {\n");
        builder.append("\t@Test\n");
        builder.append("\tpublic void test() throws Exception {\n");
        builder.append("\t\tif (!NewTester.test(\"").append(taskPath).append("\"))\n");
        builder.append("\t\t\tAssert.fail();\n");
        builder.append("\t}\n");
        builder.append("}\n");
        return builder.toString();
    }

    public static String changePackage(String sourceFile, String packageName) {
        if (sourceFile.startsWith("package ")) {
            int index = sourceFile.indexOf(';');
            if (index == -1) {
                return sourceFile;
            }
            sourceFile = sourceFile.substring(index + 1);
        }
        if (packageName.length() == 0) {
            return sourceFile;
        }
        sourceFile = "package " + packageName + ";\n\n" + sourceFile;
        return sourceFile;
    }

    public static String createTestStub(String location, String name, Project project, Task task) {
        PsiDirectory directory = FileUtilities.getPsiDirectory(project, location);
        String inputClass = task.inputClass;
        String inputClassShort = inputClass.substring(inputClass.lastIndexOf('.') + 1);
        String outputClass = task.outputClass;
        String outputClassShort = outputClass.substring(outputClass.lastIndexOf('.') + 1);
        String packageName = FileUtilities.getPackage(directory);
        String template = createTestCaseClassTemplateIfNeeded(project);
        return new Template(template).apply("package", packageName, "InputClass", inputClassShort, "InputClassFQN",
                inputClass, "OutputClass", outputClassShort, "OutputClassFQN", outputClass, "TestCaseClass", name);
    }



    static String getSimpleName(String className) {
        int position = className.lastIndexOf('.');
        if (position != -1) {
            className = className.substring(position + 1);
        }
        return className;
    }
}
