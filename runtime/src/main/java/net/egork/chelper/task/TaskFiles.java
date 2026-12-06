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
import java.util.Collections;
import java.util.Set;
import java.util.HashSet;
import java.util.Comparator;
import java.util.Collection;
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

    public static File testFile(File taskFile, String name, String extension) {
        return new File(new File(taskFile.getParentFile(), TESTS_DIRECTORY), name + extension);
    }

    /**
     * Order of tests: numbered ones by number, then the rest, digits inside names compared as numbers
     * (_2 before _10).
     */
    public static final Comparator<String> TEST_ORDER = new Comparator<String>() {
        @Override
        public int compare(String a, String b) {
            boolean numberA = a.matches("\\d+");
            boolean numberB = b.matches("\\d+");
            if (numberA != numberB) {
                return numberA ? -1 : 1;
            }
            int i = 0;
            int j = 0;
            while (i < a.length() && j < b.length()) {
                if (Character.isDigit(a.charAt(i)) && Character.isDigit(b.charAt(j))) {
                    int startA = i;
                    int startB = j;
                    while (i < a.length() && Character.isDigit(a.charAt(i))) {
                        i++;
                    }
                    while (j < b.length() && Character.isDigit(b.charAt(j))) {
                        j++;
                    }
                    java.math.BigInteger valueA = new java.math.BigInteger(a.substring(startA, i));
                    java.math.BigInteger valueB = new java.math.BigInteger(b.substring(startB, j));
                    int byValue = valueA.compareTo(valueB);
                    if (byValue != 0) {
                        return byValue;
                    }
                } else {
                    if (a.charAt(i) != b.charAt(j)) {
                        return Character.compare(a.charAt(i), b.charAt(j));
                    }
                    i++;
                    j++;
                }
            }
            return a.length() != b.length() ? Integer.compare(a.length(), b.length()) : a.compareTo(b);
        }
    };

    /** Names of the tests that have an input file, in order. */
    public static List<String> testNames(File taskFile) {
        List<String> names = new ArrayList<String>();
        String[] files = new File(taskFile.getParentFile(), TESTS_DIRECTORY).list();
        if (files != null) {
            for (String file : files) {
                if (file.endsWith(INPUT_EXTENSION) && file.length() > INPUT_EXTENSION.length()) {
                    names.add(file.substring(0, file.length() - INPUT_EXTENSION.length()));
                }
            }
        }
        Collections.sort(names, TEST_ORDER);
        return names;
    }

    /**
     * Reads the task with its tests. A test is an input file in the tests directory, with an answer file
     * of the same name if its answer is known; the name of the file is the name of the test. Nothing is
     * renamed or renumbered: tests can be added, removed and named by hand.
     */
    public static Task load(File taskFile) throws IOException {
        if (!hasOwnDirectory(taskFile)) {
            return MAPPER.readValue(taskFile, Task.class);
        }
        JsonNode tree = MAPPER.readTree(taskFile);
        List<String> disabled = new ArrayList<String>();
        JsonNode disabledNode = tree.get(DISABLED_TESTS);
        if (disabledNode != null && disabledNode.isArray()) {
            for (JsonNode node : disabledNode) {
                disabled.add(node.asText());
            }
        }
        Task task = MAPPER.treeToValue(tree, Task.class);
        List<Test> tests = new ArrayList<Test>();
        for (String name : testNames(taskFile)) {
            File answer = testFile(taskFile, name, ANSWER_EXTENSION);
            tests.add(new Test(read(testFile(taskFile, name, INPUT_EXTENSION)), answer.isFile() ? read(answer) : null,
                    tests.size(), !disabled.contains(name), name));
        }
        return task.setTests(tests.toArray(new Test[0]));
    }

    /**
     * @return a name for a new test: prefix followed by the first number after those in use, so "" gives
     * the next numbered test and "_" the next test kept by stress testing
     */
    public static String freeName(Collection<String> taken, String prefix) {
        int next = 1;
        for (String name : taken) {
            if (name.startsWith(prefix) && name.substring(prefix.length()).matches("\\d{1,9}")) {
                next = Math.max(next, Integer.parseInt(name.substring(prefix.length())) + 1);
            }
        }
        return prefix + next;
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
        // tests that have no files yet get the next free numbers
        List<String> names = new ArrayList<String>();
        for (Test test : tests) {
            if (test.name != null && !names.contains(test.name)) {
                names.add(test.name);
            }
        }
        String[] nameOf = new String[tests.length];
        Set<String> used = new HashSet<String>();
        for (int i = 0; i < tests.length; i++) {
            String name = tests[i].name;
            if (name == null || !used.add(name)) {
                name = freeName(names, "");
                names.add(name);
                used.add(name);
                // an output left under this name belongs to a test that is gone
                Files.deleteIfExists(testFile(taskFile, name, OUTPUT_EXTENSION).toPath());
            }
            nameOf[i] = name;
        }
        ObjectNode tree = MAPPER.valueToTree(task);
        tree.remove("tests");
        ArrayNode disabled = MAPPER.createArrayNode();
        for (int i = 0; i < tests.length; i++) {
            if (!tests[i].active) {
                disabled.add(nameOf[i]);
            }
        }
        if (disabled.size() != 0) {
            tree.set(DISABLED_TESTS, disabled);
        }
        write(taskFile, MAPPER.writeValueAsString(tree));

        File testsDirectory = new File(directory, TESTS_DIRECTORY);
        Files.createDirectories(testsDirectory.toPath());
        for (int i = 0; i < tests.length; i++) {
            write(testFile(taskFile, nameOf[i], INPUT_EXTENSION), tests[i].input == null ? "" : tests[i].input);
            File answer = testFile(taskFile, nameOf[i], ANSWER_EXTENSION);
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
                if (!used.contains(name.substring(0, dot))) {
                    Files.deleteIfExists(file.toPath());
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
