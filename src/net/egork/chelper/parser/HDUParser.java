package net.egork.chelper.parser;

import com.intellij.openapi.util.IconLoader;
import net.egork.chelper.checkers.TokenChecker;
import net.egork.chelper.task.StreamConfiguration;
import net.egork.chelper.task.Task;
import net.egork.chelper.task.Test;
import net.egork.chelper.task.TestType;
import net.egork.chelper.util.FileUtilities;
import org.apache.commons.lang.StringEscapeUtils;

import javax.swing.*;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @author GYSHGX868
 */
public class HDUParser implements Parser {
    private Map<String, String> problems = new HashMap<>();

    @Override
    public Icon getIcon() {
        return IconLoader.getIcon("/icons/hdu.png");
    }

    @Override
    public String getName() {
        return "HDU";
    }

    private static String parseTextBetween(String first, String second) {
        return "(?is)(?<=" + first + ").*?(?=" + second + ")";
    }

    @Override
    public void getContests(DescriptionReceiver receiver) {
        String contestsPage = FileUtilities.getWebPageContent("http://acm.hdu.edu.cn/listproblem.php?vol=1", "UTF-8");
        if (contestsPage == null) {
            return;
        }
        Pattern pattern = Pattern.compile(parseTextBetween("<p class=footer_link><font size=3>", "</a></font></p>"));
        Matcher matcher = pattern.matcher(contestsPage);
        if (!matcher.find()) {
            return;
        }
        int additionalPagesCount = matcher.group(0).split("</a>").length;
        for (int i = 1; i <= additionalPagesCount; i++) {
            String page = FileUtilities.getWebPageContent("http://acm.hdu.edu.cn/listproblem.php?vol=" + i, "UTF-8");
            if (page == null) {
                continue;
            }
            List<Description> descriptions = new ArrayList<>();
            pattern = Pattern.compile(parseTextBetween("\"javascript\">p", ";</script>"));
            matcher = pattern.matcher(page);
            if (!matcher.find()) {
                return;
            }
            String[] problems = matcher.group(0).split(";");
            for (String problem : problems) {
                String[] info = problem.split(",");
                String id = info[1];
                String name = info[3].replace("\"", "").trim();
                this.problems.put(id, name);
                descriptions.add(new Description(id, id + ". " + name));
            }
            if (receiver.isStopped()) {
                return;
            }
            receiver.receiveDescriptions(descriptions);
        }
    }

    @Override
    public void parseContest(String id, DescriptionReceiver receiver) {
        List<Description> ids = new ArrayList<>();
        ids.add(new Description(id, problems.get(id)));
        if (!receiver.isStopped()) {
            receiver.receiveDescriptions(ids);
        }
    }

    @Override
    public Task parseTask(Description description) {
        String text = FileUtilities.getWebPageContent("http://acm.hdu.edu.cn/showproblem.php?pid=" + description.id);
        if (text == null) {
            return null;
        }
        Collection<Task> tasks = parseTaskFromHTML(text);
        if (!tasks.isEmpty()) {
            return tasks.iterator().next();
        }
        return null;
    }

    @Override
    public TestType defaultTestType() {
        return TestType.SINGLE;
    }

    @Override
    public Collection<Task> parseTaskFromHTML(String html) {
        Pattern pattern = Pattern.compile(parseTextBetween("<title>", "</title>"));
        Matcher matcher = pattern.matcher(html);
        if (!matcher.find()) {
            return Collections.emptyList();
        }
        String title = matcher.group(0);
        String contestName = "HDU";
        String letter = title.replace("Problem - ", "");

        pattern = Pattern.compile(parseTextBetween("<h1 style='color:#1A5CC8'>", "</h1>"));
        matcher = pattern.matcher(html);
        if (!matcher.find()) {
            return Collections.emptyList();
        }
        String taskName = matcher.group(0);

        pattern = Pattern.compile(parseTextBetween("Memory Limit: ", "/"));
        matcher = pattern.matcher(html);
        if (!matcher.find()) {
            return Collections.emptyList();
        }
        String heapMemory = String.valueOf(Integer.parseInt(matcher.group(0)) / 1024) + "M";

        StreamConfiguration inputType = StreamConfiguration.STANDARD;
        StreamConfiguration outputType = StreamConfiguration.STANDARD;

        List<Test> tests = new ArrayList<>();
        pattern = Pattern.compile(parseTextBetween(
                "Sample Input</div><div class=panel_content><pre><div style=\"font-family:Courier New,Courier,monospace;\">"
                , "</div></pre></div>"));
        matcher = pattern.matcher(html);
        if (!matcher.find()) {
            return Collections.emptyList();
        }
        String testInput = matcher.group(0);

        pattern = Pattern.compile(parseTextBetween(
                "Sample Output</div><div class=panel_content><pre><div style=\"font-family:Courier New,Courier,monospace;\">"
                , "</div></pre></div>"));
        matcher = pattern.matcher(html);
        if (!matcher.find()) {
            return Collections.emptyList();
        }
        String testOutput = matcher.group(0);

        tests.add(new Test(StringEscapeUtils.unescapeHtml(testInput),
                StringEscapeUtils.unescapeHtml(testOutput), tests.size()));

        String taskClass = "Task" + letter;
        String name = letter + " - " + taskName;
        return Collections.singleton(new Task(name, defaultTestType(), inputType, outputType,
                tests.toArray(new Test[tests.size()]), null, "-Xmx" + heapMemory,
                "Main", taskClass, TokenChecker.class.getCanonicalName(),
                "", new String[0], null, contestName, true,
                null, null, false, false));
    }
}
