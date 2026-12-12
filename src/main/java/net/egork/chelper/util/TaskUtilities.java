package net.egork.chelper.util;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiDocumentManager;
import net.egork.chelper.codegeneration.KotlinSolutionGenerator;
import com.intellij.openapi.vfs.VirtualFile;
import net.egork.chelper.codegeneration.SolutionGenerator;
import net.egork.chelper.task.Task;
import net.egork.chelper.task.TaskFiles;

/**
 * @author Egor Kulikov (egorku@yandex-team.ru)
 */
public class TaskUtilities {
    public static final String[] SOURCE_EXTENSIONS = {".kt", ".java"};

    public static ObjectMapper mapper = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .enable(SerializationFeature.INDENT_OUTPUT);

    /**
     * Writes the single-file version of the solution, ready for submission, to the output directory.
     * Whatever submission file was there before is removed first, so that after a failure there is no
     * file of another task left to be taken for this one.
     *
     * @return whether the file was written; false also when the work was only scheduled, which is what
     * happens for a caller that is not on the UI thread and holds a read lock
     */
    public static boolean createSourceFile(final Task task, final Project project) {
        Application application = ApplicationManager.getApplication();
        if (!application.isDispatchThread()) {
            // files are written on the UI thread; a caller that holds a read lock must not wait for it
            final boolean[] result = new boolean[1];
            Runnable onUiThread = new Runnable() {
                public void run() {
                    ExecuteUtils.allowSlowOperations(new Runnable() {
                        public void run() {
                            result[0] = createSourceFile(task, project);
                        }
                    });
                }
            };
            if (application.isReadAccessAllowed()) {
                application.invokeLater(onUiThread);
                return false;
            }
            application.invokeAndWait(onUiThread);
            return result[0];
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments();
        FileDocumentManager.getInstance().saveAllDocuments();
        final VirtualFile output = FileUtilities.createDirectoryIfMissing(project, Utilities.getData(project).outputDirectory);
        if (output == null) {
            return false;
        }
        application.runWriteAction(new Runnable() {
            public void run() {
                for (VirtualFile file : output.getChildren()) {
                    if ("java".equals(file.getExtension()) || "kt".equals(file.getExtension())) {
                        try {
                            file.delete(null);
                        } catch (java.io.IOException ignored) {
                        }
                    }
                }
            }
        });
        VirtualFile taskFile = findTaskFile(project, task);
        if (taskFile != null && "kt".equals(taskFile.getExtension())) {
            return KotlinSolutionGenerator.createSourceFile(task, project, taskFile);
        }
        return SolutionGenerator.createSourceFile(task, project);
    }

    /**
     * Finds the source file of the task by its location, without touching indices.
     */
    public static VirtualFile findTaskFile(Project project, Task task) {
        if (task == null || task.location == null || task.taskClass == null) {
            return null;
        }
        String simpleName = Utilities.getSimpleName(task.taskClass);
        for (String extension : SOURCE_EXTENSIONS) {
            VirtualFile file = FileUtilities.getFile(project, task.location + "/" + simpleName + extension);
            if (file != null) {
                return file;
            }
        }
        return null;
    }

    /**
     * @return the helper classes that live next to the task and travel with it
     */
    public static String[] testAndGeneratorClasses(Task task) {
        if (task.generator == null || task.generator.isEmpty()) {
            return task.testClasses;
        }
        String[] result = java.util.Arrays.copyOf(task.testClasses, task.testClasses.length + 1);
        result[task.testClasses.length] = task.generator;
        return result;
    }

    /**
     * @return whether the text is an http(s) address with a host. Task addresses come from the browser
     * and from tools; only such ones are opened or handed to the submitter.
     */
    public static boolean isWebAddress(String url) {
        return net.egork.chelper.submit.Web.isWebAddress(url);
    }

    public static boolean isKotlinTask(Project project, Task task) {
        VirtualFile file = findTaskFile(project, task);
        return file != null && "kt".equals(file.getExtension());
    }

    /**
     * @return path of the settings file of the task, relative to the project
     */
    public static String getTaskFileLocation(String location, String name) {
        if (location != null && name != null) {
            if (hasOwnDirectory(location, name)) {
                return location + "/" + TaskFiles.TASK_FILE;
            }
            return location + "/" + getTaskFileName(name);
        }
        return null;
    }

    /**
     * Tasks get a directory of their own, named after the task; tasks created by older versions share
     * a directory and keep everything in one json file each.
     */
    public static boolean hasOwnDirectory(String location, String name) {
        if (location == null || name == null) {
            return false;
        }
        // the directory is named after the task, with a number added when that name was taken
        String directory = location.substring(location.lastIndexOf('/') + 1);
        if (location.indexOf('/') == -1) {
            return false;
        }
        // as it is named now, or as it was before a name had a length it could not go over
        for (String expected : new String[]{directoryName(name), TaskFiles.directoryName(name)}) {
            if (directory.startsWith(expected) && directory.substring(expected.length()).matches("(_\\d+)?")) {
                return true;
            }
        }
        return false;
    }

    /** A name from outside is not taken whole: this many characters of it are the name of a directory or a class. */
    public static final int MAX_NAME = net.egork.chelper.rust.RustTasks.MAX_NAME;

    private static final java.util.Set<String> DEVICES = new java.util.HashSet<String>(java.util.Arrays.asList(
            "con", "prn", "aux", "nul", "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
            "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9"));

    /** Whether Windows keeps the name for a device, with any extension: no file or directory can have it. */
    public static boolean isDeviceName(String name) {
        return name != null && DEVICES.contains(name.toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * The name of the directory, and of the package, of a new task: what {@link TaskFiles#directoryName}
     * makes of the name of the task, {@link #MAX_NAME} characters of it at most, and not the name of a
     * device of Windows, which gets {@code task_} before it. The rules of a task of the other languages.
     */
    public static String directoryName(String name) {
        String whole = TaskFiles.directoryName(name);
        String cut = whole.length() > MAX_NAME ? whole.substring(0, MAX_NAME) : whole;
        return isDeviceName(cut) ? "task_" + cut : cut;
    }

    public static boolean hasOwnDirectory(Task task) {
        return task != null && hasOwnDirectory(task.location, task.name);
    }

    /**
     * The check to make before a whole directory is moved or deleted as "the task": besides being named
     * after the task, the directory has to hold the task file of a task of the new layout. A task from
     * before that shares its directory with others.
     */
    public static boolean ownsItsDirectory(Project project, Task task) {
        if (!hasOwnDirectory(task)) {
            return false;
        }
        java.io.File file = FileUtilities.ioFile(project, task.location + "/" + TaskFiles.TASK_FILE);
        return file != null && file.isFile() && TaskFiles.hasOwnDirectory(file);
    }

    public static String getTaskFileName(String name) {
        if (name == null) {
            return null;
        }
        return canonize(name) + ".json";
    }

    public static String replaceCyrillics(String filename) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < filename.length(); i++) {
            char c = filename.charAt(i);
            switch (c) {
                case 'а':
                    builder.append('a');
                    break;
                case 'б':
                    builder.append('b');
                    break;
                case 'в':
                    builder.append('v');
                    break;
                case 'г':
                    builder.append('g');
                    break;
                case 'д':
                    builder.append('d');
                    break;
                case 'е':
                    builder.append('e');
                    break;
                case 'ё':
                    builder.append("jo");
                    break;
                case 'ж':
                    builder.append('j');
                    break;
                case 'з':
                    builder.append('z');
                    break;
                case 'и':
                    builder.append('i');
                    break;
                case 'й':
                    builder.append('j');
                    break;
                case 'к':
                    builder.append('k');
                    break;
                case 'л':
                    builder.append('l');
                    break;
                case 'м':
                    builder.append('m');
                    break;
                case 'н':
                    builder.append('n');
                    break;
                case 'о':
                    builder.append('o');
                    break;
                case 'п':
                    builder.append('p');
                    break;
                case 'р':
                    builder.append('r');
                    break;
                case 'с':
                    builder.append('s');
                    break;
                case 'т':
                    builder.append('t');
                    break;
                case 'у':
                    builder.append('u');
                    break;
                case 'ф':
                    builder.append('f');
                    break;
                case 'х':
                    builder.append('h');
                    break;
                case 'ц':
                    builder.append('c');
                    break;
                case 'ч':
                    builder.append("ch");
                    break;
                case 'ш':
                    builder.append("sh");
                    break;
                case 'щ':
                    builder.append("sch");
                    break;
                case 'ъ':
                    break;
                case 'ы':
                    builder.append('y');
                    break;
                case 'ь':
                    break;
                case 'э':
                    builder.append('e');
                    break;
                case 'ю':
                    builder.append("ju");
                    break;
                case 'я':
                    builder.append("ja");
                    break;
                case 'А':
                    builder.append('A');
                    break;
                case 'Б':
                    builder.append('B');
                    break;
                case 'В':
                    builder.append('V');
                    break;
                case 'Г':
                    builder.append('G');
                    break;
                case 'Д':
                    builder.append('D');
                    break;
                case 'Е':
                    builder.append('E');
                    break;
                case 'Ё':
                    builder.append("Jo");
                    break;
                case 'Ж':
                    builder.append('J');
                    break;
                case 'З':
                    builder.append('Z');
                    break;
                case 'И':
                    builder.append('I');
                    break;
                case 'Й':
                    builder.append('J');
                    break;
                case 'К':
                    builder.append('K');
                    break;
                case 'Л':
                    builder.append('L');
                    break;
                case 'М':
                    builder.append('M');
                    break;
                case 'Н':
                    builder.append('N');
                    break;
                case 'О':
                    builder.append('O');
                    break;
                case 'П':
                    builder.append('P');
                    break;
                case 'Р':
                    builder.append('R');
                    break;
                case 'С':
                    builder.append('S');
                    break;
                case 'Т':
                    builder.append('T');
                    break;
                case 'У':
                    builder.append('U');
                    break;
                case 'Ф':
                    builder.append('F');
                    break;
                case 'Х':
                    builder.append('H');
                    break;
                case 'Ц':
                    builder.append('C');
                    break;
                case 'Ч':
                    builder.append("Ch");
                    break;
                case 'Ш':
                    builder.append("Sh");
                    break;
                case 'Щ':
                    builder.append("Sch");
                    break;
                case 'Ъ':
                    break;
                case 'Ы':
                    builder.append('Y');
                    break;
                case 'Ь':
                    break;
                case 'Э':
                    builder.append('E');
                    break;
                case 'Ю':
                    builder.append("Ju");
                    break;
                case 'Я':
                    builder.append("Ja");
                    break;
                default:
                    builder.append(c);
            }
        }
        return builder.toString();
    }

    public static String canonize(String filename) {
        filename = filename.replaceAll("[\\\\?%*:|\"<>/]", "-");
        while (filename.endsWith("."))
            filename = filename.substring(0, filename.length() - 1);
        filename = replaceCyrillics(filename);
        return filename;
    }

    /**
     * @return a class name made of the letters and digits of the task name; always a valid identifier,
     * whatever the name is
     */
    public static String createClassName(String name) {
        String source = replaceCyrillics(name == null ? "" : name);
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c < 128 && (Character.isLetterOrDigit(c) || c == '_')) {
                result.append(c);
            }
        }
        if (result.length() == 0 || Character.isDigit(result.charAt(0))) {
            result.insert(0, "Task");
        }
        return result.toString();
    }
}
