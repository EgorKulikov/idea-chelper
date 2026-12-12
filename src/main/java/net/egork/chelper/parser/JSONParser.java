package net.egork.chelper.parser;

import net.egork.chelper.checkers.TokenChecker;
import net.egork.chelper.task.StreamConfiguration;
import net.egork.chelper.task.Task;
import net.egork.chelper.task.Test;
import net.egork.chelper.task.TestType;
import net.egork.chelper.tester.StdinInteractor;
import net.egork.chelper.util.FileUtilities;
import net.egork.chelper.util.TaskUtilities;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collection;
import java.util.Collections;

/**
 * Reads a task as Competitive Companion (https://github.com/jmerle/competitive-companion) sends it.
 */
public class JSONParser {
    /** More tests than this in a description is not a task: something else was sent to the port. */
    public static final int MAX_TESTS = net.egork.chelper.rust.RustTasks.MAX_TESTS;

    /** What was sent is a task description, and one that is not made a task of: the message says why. */
    public static class Refused extends RuntimeException {
        public Refused(String message) {
            super(message);
        }
    }

    /**
     * @return the task, or nothing if the text is not a task description
     * @throws Refused if it is one that is not made a task of
     */
    public Collection<Task> parse(String html) {
        try {
            JSONObject obj = new JSONObject(html);

            String taskName = obj.getString("name");
            String contestName = obj.getString("group");

            JSONObject languages = obj.getJSONObject("languages");
            JSONObject java = languages.getJSONObject("java");

            // class names end up in file names and in generated source, so only real identifiers pass
            String mainClass = java.optString("mainClass", "Main");
            if (!FileUtilities.isValidClassName(mainClass)) {
                mainClass = "Main";
            }
            String taskClass = TaskUtilities.replaceCyrillics(java.optString("taskClass", ""));
            if (!FileUtilities.isValidClassName(taskClass)) {
                taskClass = null;
            } else {
                // the name of the class is the name of a file: not all of a long one, and not a device of Windows
                if (taskClass.length() > TaskUtilities.MAX_NAME) {
                    taskClass = taskClass.substring(0, TaskUtilities.MAX_NAME);
                }
                if (TaskUtilities.isDeviceName(taskClass)) {
                    taskClass = "Task" + taskClass;
                }
            }

            int memoryLimit = obj.getInt("memoryLimit");

            TestType type = stringToTestType(obj.getString("testType"));
            StreamConfiguration inputConfig = parseStreamConfiguration(obj.getJSONObject("input"));
            StreamConfiguration outputConfig = parseStreamConfiguration(obj.getJSONObject("output"));

            JSONArray testsArr = obj.getJSONArray("tests");
            if (testsArr.length() > MAX_TESTS) {
                throw new Refused("it has " + testsArr.length() + " tests: more than " + MAX_TESTS + " is not a task");
            }
            Test[] tests = new Test[testsArr.length()];

            for (int i = 0, iMax = testsArr.length(); i < iMax; i++) {
                JSONObject testObj = testsArr.getJSONObject(i);

                String testInput = testObj.getString("input");
                String testOutput = testObj.getString("output");

                tests[i] = new Test(testInput, testOutput);
            }

            // An interactive task is one talked to from the console. What is read here is never a command:
            // the externalInteractor of a task is run on this machine, and only the user gives it.
            Task task = new Task(taskName, type, inputConfig, outputConfig, tests,
                    null, "-Xmx" + memoryLimit + "M", mainClass, taskClass,
                    TokenChecker.class.getCanonicalName(), "",
                    new String[0], null, contestName, true,
                    null, null, false, false, null, obj.optBoolean("interactive", false),
                    obj.optBoolean("interactive", false) ? StdinInteractor.class.getCanonicalName() : null);

            String url = obj.optString("url", null);
            String address = net.egork.chelper.submit.Web.address(url);
            if (address != null) {
                task = task.setUrl(address);
            }

            return Collections.singleton(task);
        } catch (JSONException e) {
            return Collections.emptyList();
        }
    }

    private StreamConfiguration parseStreamConfiguration(JSONObject obj) {
        String type = obj.getString("type");

        switch (type) {
            case "stdin":
            case "stdout":
                return StreamConfiguration.STANDARD;
            case "file":
                // The name comes from the browser and ends up in the source of the task: a file that is
                // not just a name is not opened, and the task reads and writes the standard streams, as a
                // task of the other languages does.
                String fileName = obj.optString("fileName", "");
                if (!net.egork.chelper.rust.RustTasks.INSTANCE.isBareFileName(fileName)) {
                    return StreamConfiguration.STANDARD;
                }
                return new StreamConfiguration(StreamConfiguration.StreamType.CUSTOM, fileName);
            case "regex":
                String regex = obj.getString("pattern");
                return new StreamConfiguration(StreamConfiguration.StreamType.LOCAL_REGEXP, regex);
        }

        return null;
    }

    private TestType stringToTestType(String str) {
        switch (str) {
            case "single":
                return TestType.SINGLE;
            case "multiNumber":
                return TestType.MULTI_NUMBER;
            case "multiEOF":
                return TestType.MULTI_EOF;
        }

        return TestType.SINGLE;
    }
}
