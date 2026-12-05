package net.egork.chelper.actions;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import net.egork.chelper.util.Utilities;
import org.jetbrains.annotations.NotNull;

/**
 * Base for actions that only make sense in a project with chelper.properties.
 */
public abstract class CHelperAction extends AnAction {
    @Override
    public void update(@NotNull AnActionEvent e) {
        e.getPresentation().setEnabledAndVisible(e.getProject() != null && Utilities.isEligible(e.getProject()));
    }

    @NotNull
    @Override
    public ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }
}
