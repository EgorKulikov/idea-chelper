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
import java.util.ArrayList;
import java.util.Arrays;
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

    private static final ObjectMapper MAPPER = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .enable(SerializationFeature.INDENT_OUTPUT);

    private TaskFiles() {
    }

    /**
     * @return whether the file is the settings file of a task that has a directory of its own
     */
    public static boolean hasOwnDirectory(File taskFile) {
        return TASK_FILE.equals(taskFile.getName());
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

    public static Task load(File taskFile) throws IOException {
        if (!hasOwnDirectory(taskFile)) {
            return MAPPER.readValue(taskFile, Task.class);
        }
        JsonNode tree = MAPPER.readTree(taskFile);
        List<Integer> disabled = new ArrayList<Integer>();
        JsonNode disabledNode = tree.get(DISABLED_TESTS);
        if (disabledNode != null && disabledNode.isArray()) {
            for (JsonNode node : disabledNode) {
                disabled.add(node.asInt());
            }
        }
        Task task = MAPPER.treeToValue(tree, Task.class);
        List<Test> tests = new ArrayList<Test>();
        while (true) {
            int index = tests.size();
            File input = testFile(taskFile, index, INPUT_EXTENSION);
            if (!input.isFile()) {
                break;
            }
            File answer = testFile(taskFile, index, ANSWER_EXTENSION);
            tests.add(new Test(read(input), answer.isFile() ? read(answer) : null, index,
                    !disabled.contains(index + 1)));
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
                if (dot <= 0 || !Arrays.asList(INPUT_EXTENSION, ANSWER_EXTENSION, OUTPUT_EXTENSION).contains(name.substring(dot))) {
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
