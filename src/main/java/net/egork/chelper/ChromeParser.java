package net.egork.chelper;

import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.wm.WindowManager;
import net.egork.chelper.actions.NewTaskDefaultAction;
import net.egork.chelper.parser.*;
import net.egork.chelper.task.Task;
import net.egork.chelper.util.ExecuteUtils;
import net.egork.chelper.util.Messenger;
import net.egork.chelper.util.Utilities;

import javax.swing.*;
import java.awt.*;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Listens on a local port for tasks sent by a browser extension (Competitive Companion speaks this
 * protocol: an HTTP POST whose body is a parser name on the first line followed by the payload).
 *
 * @author egorku@yandex-team.ru
 */
public class ChromeParser {
    private static final int PORT = 4243;
    private static final Map<String, Parser> TASK_PARSERS;

    static {
        Map<String, Parser> taskParsers = new HashMap<String, Parser>();
        taskParsers.put("yandex", new YandexParser());
        taskParsers.put("codeforces", new CodeforcesParser());
        taskParsers.put("hackerrank", new HackerRankParser());
        taskParsers.put("facebook", new FacebookParser());
        taskParsers.put("usaco", new UsacoParser());
        taskParsers.put("gcj", new GCJParser());
        taskParsers.put("bayan", new BayanParser());
        taskParsers.put("kattis", new KattisParser());
        taskParsers.put("codechef", new CodeChefParser());
        taskParsers.put("hackerearth", new HackerEarthParser());
        taskParsers.put("atcoder", new AtCoderParser());
        taskParsers.put("csacademy", new CSAcademyParser());
        taskParsers.put("new-gcj", new NewGCJParser());
        taskParsers.put("gcj3", new GCJ3Parser());
        taskParsers.put("json", new JSONParser());
        TASK_PARSERS = Collections.unmodifiableMap(taskParsers);
    }

    private ChromeParser() {
    }

    public static void start(final Project project, Disposable parent) {
        final ServerSocket serverSocket;
        try {
            serverSocket = new ServerSocket(PORT, 50, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            Messenger.publishMessage("Could not open port " + PORT + " for the task parser, probably another " +
                    "CHelper project is open. Tasks sent from the browser go to that project.", NotificationType.WARNING);
            return;
        }
        Disposer.register(parent, () -> {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        });
        Thread thread = new Thread(() -> {
            while (!serverSocket.isClosed()) {
                try (Socket socket = serverSocket.accept()) {
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) ;
                    final String type = reader.readLine();
                    StringBuilder builder = new StringBuilder();
                    String s;
                    while ((s = reader.readLine()) != null)
                        builder.append(s).append('\n');
                    final String page = builder.toString();
                    ApplicationManager.getApplication().invokeLater(
                            () -> ExecuteUtils.allowSlowOperations(() -> receive(project, type, page)),
                            project.getDisposed());
                } catch (Throwable ignored) {
                }
            }
        }, "CHelper task parser");
        thread.setDaemon(true);
        thread.start();
    }

    private static void receive(Project project, String type, String page) {
        if (type == null || !TASK_PARSERS.containsKey(type)) {
            Messenger.publishMessage("Unknown task type from browser parser: " + type, NotificationType.WARNING);
            return;
        }
        Collection<Task> tasks = TASK_PARSERS.get(type).parseTaskFromHTML(page);
        if (tasks.isEmpty()) {
            Messenger.publishMessage("Unable to parse task from " + type, NotificationType.WARNING);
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
