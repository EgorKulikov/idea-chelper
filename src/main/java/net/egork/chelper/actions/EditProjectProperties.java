package net.egork.chelper.actions;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;
import net.egork.chelper.ProjectData;
import net.egork.chelper.ui.ProjectDataDialog;
import net.egork.chelper.util.Utilities;

/**
 * @author Egor Kulikov (egorku@yandex-team.ru)
 */
public class EditProjectProperties extends AnAction {
    @Override
    public void update(AnActionEvent e) {
        e.getPresentation().setEnabledAndVisible(e.getProject() != null);
    }

    @Override
    public ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    public void actionPerformed(AnActionEvent e) {
        final Project project = Utilities.getProject(e.getDataContext());
        ProjectData data = Utilities.getData(project);
        if (data == null) {
            // a project that is not set up yet: settings that fit it, to be looked at and saved
            data = ProjectData.defaultsFor(project);
        }
        ProjectData result = ProjectDataDialog.edit(project, data);
        if (result != null) {
            result.save(project);
            Utilities.activate(project, result);
            Utilities.fixLibrary(project);
        }
    }
}
