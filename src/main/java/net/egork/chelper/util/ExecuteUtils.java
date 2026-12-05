package net.egork.chelper.util;

import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.util.SlowOperations;

/**
 * Created by Scruel on 2017/9/8.
 * Github : https://github.com/scruel
 */
public class ExecuteUtils {
    private ExecuteUtils() {
    }

    public static void executeStrictWriteAction(final Runnable action) {
        final Application application = ApplicationManager.getApplication();
        if (application.isDispatchThread() && application.isWriteAccessAllowed()) {
            action.run();
        } else {
            application.invokeLater(() -> application.runWriteAction(action));
        }
    }

    public static void executeStrictWriteActionAndWait(final Runnable action) {
        final Application application = ApplicationManager.getApplication();
        if (application.isDispatchThread()) {
            application.runWriteAction(action);
        } else {
            application.invokeAndWait(() -> application.runWriteAction(action));
        }
    }

    /**
     * CHelper does index lookups and file generation in direct response to a user action or to a task
     * arriving from the browser; the user is waiting for exactly that, so it is treated like an action.
     */
    public static void allowSlowOperations(Runnable action) {
        AccessToken token;
        try {
            token = SlowOperations.startSection(SlowOperations.ACTION_PERFORM);
        } catch (Throwable e) {
            // the section API is internal to the platform; without it the IDE only logs a complaint
            token = null;
        }
        try {
            action.run();
        } finally {
            if (token != null) {
                token.finish();
            }
        }
    }
}
