package net.egork.chelper;

import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.WindowManager;
import net.egork.chelper.actions.NewTaskDefaultAction;
import net.egork.chelper.parser.JSONParser;
import net.egork.chelper.task.Task;
import net.egork.chelper.util.ExecuteUtils;
import net.egork.chelper.util.Messenger;
import net.egork.chelper.util.Utilities;

import javax.swing.*;
import java.awt.*;
import java.util.Collection;

/**
 * Turns what the browser sent (see TaskListener) into Java and Kotlin tasks.
 *
 * @author egorku@yandex-team.ru
 */
public class ChromeParser {
    private static final JSONParser PARSER = new JSONParser();

    private ChromeParser() {
    }

    /**
     * Takes what the task listener got from the browser: a first line saying what follows ("json" is
     * what Competitive Companion sends), then the task. Called on the listener's thread.
     */
    public static void receive(final Project project, String body) {
        int lineEnd = body.indexOf('\n');
        final String type = (lineEnd == -1 ? body : body.substring(0, lineEnd)).trim();
        final String page = lineEnd == -1 ? "" : body.substring(lineEnd + 1);
        ApplicationManager.getApplication().invokeLater(
                () -> ExecuteUtils.allowSlowOperations(() -> receive(project, type, page)),
                project.getDisposed());
    }

    private static void receive(Project project, String type, String page) {
        if (!"json".equals(type)) {
            Messenger.publishMessage("Unknown kind of task from the browser. CHelper understands what " +
                    "Competitive Companion sends.", NotificationType.WARNING);
            return;
        }
        Collection<Task> tasks;
        try {
            tasks = PARSER.parse(page);
        } catch (JSONParser.Refused e) {
            Messenger.publishMessage("The task sent by the browser was not created: " + Messenger.escape(e.getMessage()),
                    NotificationType.WARNING);
            return;
        }
        if (tasks.isEmpty()) {
            Messenger.publishMessage("Unable to parse the task sent by the browser", NotificationType.WARNING);
            return;
        }
        JFrame projectFrame = WindowManager.getInstance().getFrame(project);
        if (projectFrame != null && projectFrame.getState() == JFrame.ICONIFIED) {
            projectFrame.setState(Frame.NORMAL);
        }
        for (Task task : tasks) {
            task = task.setTemplate(Utilities.getDefaultTask().template);
            NewTaskDefaultAction.createTaskInDefaultDirectory(project, task, true);
        }
    }
}
