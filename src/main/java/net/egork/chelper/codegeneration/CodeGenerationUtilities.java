package net.egork.chelper.codegeneration;

import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.search.GlobalSearchScope;
import net.egork.chelper.task.Task;
import net.egork.chelper.task.Test;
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
        return new Template(template).apply("package", packageName, "InputClass", inputClassShort, "InputClassFQN",
                inputClass, "OutputClass", outputClassShort, "OutputClassFQN", outputClass, "TaskClass", name);
    }

    public static String createTaskClassTemplateIfNeeded(Project project, String templateName) {
        VirtualFile file = FileUtilities.getFile(project, templateName == null ? "TaskClass.template" : templateName);
        String result = null;
        if (file != null) {
            result = FileUtilities.readTextFile(file);
        }
        if (result == null && templateName != null) {
            file = FileUtilities.getFile(project, "TaskClass.template");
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
                "\n" +
                "public class %TaskClass% {\n" +
                "    public void solve(int testNumber, %InputClass% in, %OutputClass% out) {\n" +
                "    }\n" +
                "}\n";
        FileUtilities.writeTextFile(ProjectUtil.guessProjectDir(project), "TaskClass.template", template);
        return template;
    }

    /**
     * @return source of a new stress test generator, in the language of the project
     */
    public static String createGeneratorStub(String location, String name, Project project) {
        String packageName = FileUtilities.getPackage(FileUtilities.getPsiDirectory(project, location));
        String template;
        if (isKotlin(project)) {
            template = kotlinTemplate(project, "TestGeneratorClassKotlin.template", "package %package%\n" +
                    "\n" +
                    "import net.egork.chelper.task.Test\n" +
                    "import net.egork.chelper.tester.TestGenerator\n" +
                    "import java.util.Random\n" +
                    "\n" +
                    "class %GeneratorClass% : TestGenerator {\n" +
                    "    private val random = Random(239)\n" +
                    "\n" +
                    "    // called with 0, 1, 2, ... until the solution fails; the failing test is added to the task\n" +
                    "    override fun generate(iteration: Int): Test {\n" +
                    "        val input = StringBuilder()\n" +
                    "        // the expected output may be null: then only crashes and the checker's verdict count\n" +
                    "        return Test(input.toString(), null)\n" +
                    "    }\n" +
                    "}\n");
        } else {
            String fileName = "TestGeneratorClass.template";
            VirtualFile file = FileUtilities.getFile(project, fileName);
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
                FileUtilities.writeTextFile(ProjectUtil.guessProjectDir(project), fileName, template);
            }
        }
        return new Template(template).apply("package", packageName, "GeneratorClass", name);
    }

    private static boolean isKotlin(Project project) {
        return Utilities.getData(project) != null && Utilities.getData(project).isKotlin();
    }

    private static String kotlinTemplate(Project project, String fileName, String defaultText) {
        VirtualFile file = FileUtilities.getFile(project, fileName);
        String text = file == null ? null : FileUtilities.readTextFile(file);
        if (text != null) {
            return text;
        }
        FileUtilities.writeTextFile(ProjectUtil.guessProjectDir(project), fileName, defaultText);
        return defaultText;
    }

    public static String createKotlinTaskClassTemplateIfNeeded(Project project, String templateName) {
        VirtualFile file = FileUtilities.getFile(project, templateName);
        String result = file == null ? null : FileUtilities.readTextFile(file);
        if (result == null && !KOTLIN_TEMPLATE.equals(templateName)) {
            file = FileUtilities.getFile(project, KOTLIN_TEMPLATE);
            result = file == null ? null : FileUtilities.readTextFile(file);
        }
        if (result != null) {
            return result;
        }
        String template = "package %package%\n" +
                "\n" +
                "import %InputClassFQN%\n" +
                "import %OutputClassFQN%\n" +
                "\n" +
                "class %TaskClass% {\n" +
                "    fun solve(testNumber: Int, inp: %InputClass%, out: %OutputClass%) {\n" +
                "    }\n" +
                "}\n";
        FileUtilities.writeTextFile(ProjectUtil.guessProjectDir(project), KOTLIN_TEMPLATE, template);
        return template;
    }

    public static String createCheckerClassTemplateIfNeeded(Project project) {
        if (isKotlin(project)) {
            return kotlinTemplate(project, "CheckerClassKotlin.template", "package %package%\n" +
                    "\n" +
                    "import net.egork.chelper.checkers.Checker\n" +
                    "import net.egork.chelper.tester.Verdict\n" +
                    "\n" +
                    "class %CheckerClass%(parameters: String) : Checker {\n" +
                    "    override fun check(input: String, expectedOutput: String?, actualOutput: String): Verdict {\n" +
                    "        return Verdict.UNDECIDED\n" +
                    "    }\n" +
                    "}\n");
        }
        VirtualFile file = FileUtilities.getFile(project, "CheckerClass.template");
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
        FileUtilities.writeTextFile(ProjectUtil.guessProjectDir(project), "CheckerClass.template", template);
        return template;
    }

    public static String createInteractorClassTemplateIfNeeded(Project project) {
        if (isKotlin(project)) {
            return kotlinTemplate(project, "InteractorClassKotlin.template", "package %package%\n" +
                    "\n" +
                    "import net.egork.chelper.tester.State\n" +
                    "import net.egork.chelper.tester.Verdict\n" +
                    "import java.io.InputStream\n" +
                    "import java.io.OutputStream\n" +
                    "\n" +
                    "class %InteractorClass% {\n" +
                    "    fun interact(input: InputStream, solutionOutput: InputStream, solutionInput: OutputStream, state: State<Boolean>): Verdict {\n" +
                    "        return Verdict.UNDECIDED\n" +
                    "    }\n" +
                    "}\n");
        }
        VirtualFile file = FileUtilities.getFile(project, "InteractorClass.template");
        if (file != null) {
            return FileUtilities.readTextFile(file);
        }
        String template = "package %package%;\n" +
                "\n" +
                "import net.egork.chelper.tester.Verdict;\n" +
                "import net.egork.chelper.tester.State;\n" +
                "import java.io.InputStream;\n" +
                "import java.io.OutputStream;\n" +
                "\n" +
                "public class %InteractorClass% {\n" +
                "    public Verdict interact(InputStream input, InputStream solutionOutput, OutputStream solutionInput, State<Boolean> state) {\n" +
                "        return Verdict.UNDECIDED;\n" +
                "    }\n" +
                "}\n";
        FileUtilities.writeTextFile(ProjectUtil.guessProjectDir(project), "InteractorClass.template", template);
        return template;
    }

    public static String createTestCaseClassTemplateIfNeeded(Project project) {
        if (isKotlin(project)) {
            return kotlinTemplate(project, "TestCaseClassKotlin.template", "package %package%\n" +
                    "\n" +
                    "import net.egork.chelper.task.Test\n" +
                    "import net.egork.chelper.tester.TestCase\n" +
                    "\n" +
                    "class %TestCaseClass% {\n" +
                    "    @TestCase\n" +
                    "    fun createTests(): Collection<Test> {\n" +
                    "        return emptyList()\n" +
                    "    }\n" +
                    "}\n");
        }
        VirtualFile file = FileUtilities.getFile(project, "TestCaseClass.template");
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
        FileUtilities.writeTextFile(ProjectUtil.guessProjectDir(project), "TestCaseClass.template", template);
        return template;
    }



    public static void createUnitTest(Task task, final Project project) {
        if (!Utilities.getData(project).enableUnitTests) {
            return;
        }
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
