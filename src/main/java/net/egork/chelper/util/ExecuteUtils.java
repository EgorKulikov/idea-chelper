package net.egork.chelper.util;

import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;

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
     * arriving from the browser, on the UI thread. The platform complains about that in EAP builds and
     * in the development sandbox (not in a release IDE); the call that marks such work as an action is
     * internal to the platform and the Marketplace does not take a plugin that uses it, so the work is
     * only run here. To do: move it off the UI thread.
     */
    public static void allowSlowOperations(Runnable action) {
        action.run();
    }
}
