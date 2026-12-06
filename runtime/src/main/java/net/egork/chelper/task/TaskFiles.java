package net.egork.chelper.task;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * How a task is kept on disk. A task lives in a directory of its own:
 * <pre>
 * a_task_name/
 *   ATaskName.kt     the solution, plus generator and checker if any
 *   task.json        settings
 *   tests/
 *     1.in  1.ans    input and expected answer (the answer is optional)
 *     1.out          what the solution printed on the last run
 * </pre>
 * Tasks created by older versions are a single json file that holds the tests too; those are read and
 * written as they were.
 */
public class TaskFiles {
    public static final String TASK_FILE = "task.json";
    public static final String TESTS_DIRECTORY = "tests";
    public static final String INPUT_EXTENSION = ".in";
    public static final String ANSWER_EXTENSION = ".ans";
    public static final String OUTPUT_EXTENSION = ".out";
    private static final String DISABLED_TESTS = "disabledTests";
    private static final List<String> TEST_EXTENSIONS = Arrays.asList(INPUT_EXTENSION, ANSWER_EXTENSION, OUTPUT_EXTENSION);

    private static final ObjectMapper MAPPER = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .enable(SerializationFeature.INDENT_OUTPUT);

    private TaskFiles() {
    }

    /**
     * @return whether the file is the settings file of a task that has a directory of its own. A task
     * from before that, which keeps its tests inside its one json file, is not, even if it happens to be
     * called "task".
     */
    public static boolean hasOwnDirectory(File taskFile) {
        if (!TASK_FILE.equals(taskFile.getName())) {
            return false;
        }
        if (!taskFile.isFile()) {
            return true;
        }
        try {
            return !MAPPER.readTree(taskFile).has("tests");
        } catch (IOException e) {
            return true;
        }
    }

    /**
     * @return name of the directory, and of the package, of a task: lower case words joined by underscores
     */
    public static String directoryName(String taskName) {
        StringBuilder result = new StringBuilder();
        boolean separator = false;
        for (int i = 0; i < taskName.length(); i++) {
            char c = taskName.charAt(i);
            if (c < 128 && Character.isLetterOrDigit(c)) {
                if (separator && result.length() > 0) {
                    result.append('_');
                }
                separator = false;
                result.append(Character.toLowerCase(c));
            } else {
                separator = true;
            }
        }
        if (result.length() == 0) {
            return "task";
        }
        if (Character.isDigit(result.charAt(0))) {
            result.insert(0, '_');
        }
        return result.toString();
    }

    public static File testFile(File taskFile, int index, String extension) {
        return new File(new File(taskFile.getParentFile(), TESTS_DIRECTORY), (index + 1) + extension);
    }

    /**
     * Reads the task with its tests, changing nothing on disk. Tests are the numbered input files of the
     * tests directory in the order of their numbers. This is what the tester uses: it only ever reads.
     */
    public static Task load(File taskFile) throws IOException {
        return load(taskFile, false);
    }

    /**
     * Reads the task, first closing gaps in the numbers of its test files (a test file was deleted by
     * hand), so that test k is in file k. Only the IDE does this, one caller at a time: before a run,
     * and before anything that edits the task.
     */
    public static Task loadAndRenumber(File taskFile) throws IOException {
        synchronized (TaskFiles.class) {
            return load(taskFile, true);
        }
    }

    private static List<Integer> testNumbers(File testsDirectory) {
        List<Integer> numbers = new ArrayList<Integer>();
        String[] names = testsDirectory.list();
        if (names != null) {
            for (String name : names) {
                if (!name.endsWith(INPUT_EXTENSION)) {
                    continue;
                }
                try {
                    int number = Integer.parseInt(name.substring(0, name.length() - INPUT_EXTENSION.length()));
                    if (number > 0 && name.equals(number + INPUT_EXTENSION)) {
                        numbers.add(number);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        Collections.sort(numbers);
        return numbers;
    }

    private static Task load(File taskFile, boolean renumber) throws IOException {
        if (!hasOwnDirectory(taskFile)) {
            return MAPPER.readValue(taskFile, Task.class);
        }
        ObjectNode tree = (ObjectNode) MAPPER.readTree(taskFile);
        List<Integer> disabled = new ArrayList<Integer>();
        JsonNode disabledNode = tree.get(DISABLED_TESTS);
        if (disabledNode != null && disabledNode.isArray()) {
            for (JsonNode node : disabledNode) {
                disabled.add(node.asInt());
            }
        }
        Task task = MAPPER.treeToValue(tree, Task.class);
        File testsDirectory = new File(taskFile.getParentFile(), TESTS_DIRECTORY);
        List<Integer> numbers = testNumbers(testsDirectory);
        boolean gaps = false;
        for (int index = 0; index < numbers.size(); index++) {
            gaps |= numbers.get(index) != index + 1;
        }
        if (gaps && renumber) {
            // The list of switched off tests refers to the numbers. It is rewritten first: if the moving
            // of files is cut short, the worst outcome is a test that is on when it was off.
            ArrayNode remapped = MAPPER.createArrayNode();
            for (int index = 0; index < numbers.size(); index++) {
                if (disabled.contains(numbers.get(index))) {
                    remapped.add(index + 1);
                }
            }
            if (remapped.size() != 0) {
                tree.set(DISABLED_TESTS, remapped);
            } else {
                tree.remove(DISABLED_TESTS);
            }
            write(taskFile, MAPPER.writeValueAsString(tree));
            for (int index = 0; index < numbers.size(); index++) {
                int number = numbers.get(index);
                if (number == index + 1) {
                    continue;
                }
                File input = new File(testsDirectory, number + INPUT_EXTENSION);
                if (!input.isFile()) {
                    // the directory changed under our hands: leave it, the next load sees what is there
                    throw new IOException("Test files of " + taskFile.getParentFile().getName() + " changed while they were read");
                }
                for (String extension : TEST_EXTENSIONS) {
                    File from = new File(testsDirectory, number + extension);
                    File to = new File(testsDirectory, (index + 1) + extension);
                    if (from.isFile()) {
                        Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    } else if (!INPUT_EXTENSION.equals(extension)) {
                        // what is left of a deleted test under this number
                        Files.deleteIfExists(to.toPath());
                    }
                }
            }
            return load(taskFile, false);
        }
        List<Test> tests = new ArrayList<Test>();
        for (int index = 0; index < numbers.size(); index++) {
            int number = numbers.get(index);
            File input = new File(testsDirectory, number + INPUT_EXTENSION);
            File answer = new File(testsDirectory, number + ANSWER_EXTENSION);
            tests.add(new Test(read(input), answer.isFile() ? read(answer) : null, index, !disabled.contains(number)));
        }
        return task.setTests(tests.toArray(new Test[0]));
    }

    /**
     * Writes the task; files that already have the right content are left alone.
     */
    public static void save(File taskFile, Task task) throws IOException {
        File directory = taskFile.getParentFile();
        if (directory != null) {
            Files.createDirectories(directory.toPath());
        }
        if (!hasOwnDirectory(taskFile)) {
            write(taskFile, MAPPER.writeValueAsString(task));
            return;
        }
        Test[] tests = task.tests == null ? new Test[0] : task.tests;
        ObjectNode tree = MAPPER.valueToTree(task);
        tree.remove("tests");
        ArrayNode disabled = MAPPER.createArrayNode();
        for (int i = 0; i < tests.length; i++) {
            if (!tests[i].active) {
                disabled.add(i + 1);
            }
        }
        if (disabled.size() != 0) {
            tree.set(DISABLED_TESTS, disabled);
        }
        write(taskFile, MAPPER.writeValueAsString(tree));

        File testsDirectory = new File(directory, TESTS_DIRECTORY);
        Files.createDirectories(testsDirectory.toPath());
        for (int i = 0; i < tests.length; i++) {
            write(testFile(taskFile, i, INPUT_EXTENSION), tests[i].input == null ? "" : tests[i].input);
            File answer = testFile(taskFile, i, ANSWER_EXTENSION);
            if (tests[i].output == null) {
                Files.deleteIfExists(answer.toPath());
            } else {
                write(answer, tests[i].output);
            }
        }
        // files of tests that no longer exist
        File[] files = testsDirectory.listFiles();
        if (files != null) {
            for (File file : files) {
                String name = file.getName();
                int dot = name.lastIndexOf('.');
                if (dot <= 0 || !TEST_EXTENSIONS.contains(name.substring(dot))) {
                    continue;
                }
                try {
                    if (Integer.parseInt(name.substring(0, dot)) > tests.length) {
                        Files.deleteIfExists(file.toPath());
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
    }

    public static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    public static void write(File file, String content) throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (file.isFile() && file.length() == bytes.length && Arrays.equals(Files.readAllBytes(file.toPath()), bytes)) {
            return;
        }
        Files.write(file.toPath(), bytes);
    }
}
