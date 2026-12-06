package net.egork.chelper.util;

import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.externalSystem.ExternalSystemModulePropertyManager;
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import net.egork.chelper.AutoSwitcher;
import net.egork.chelper.CHelperProjectService;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.PlatformDataKeys;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModifiableRootModel;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.libraries.Library;
import com.intellij.openapi.roots.libraries.LibraryTable;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.WindowManager;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.search.GlobalSearchScope;
import net.egork.chelper.ChromeParser;
import net.egork.chelper.ProjectData;
import net.egork.chelper.checkers.TokenChecker;
import net.egork.chelper.codegeneration.CodeGenerationUtilities;
import net.egork.chelper.configurations.TaskConfiguration;
import net.egork.chelper.configurations.TaskConfigurationType;
import net.egork.chelper.task.*;
import net.egork.chelper.tester.NewTester;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * @author Egor Kulikov (kulikov@devexperts.com)
 */
public class Utilities {
    private static Map<Project, ProjectData> eligibleProjects = new ConcurrentHashMap<Project, ProjectData>();
    // TODO: The existence of non-persistent defaultConfiguration together with persistent ProjectData is a bit weird.
    // It would be natural for everything to be persistent.
    private static Task defaultConfiguration = new Task(null, TestType.SINGLE, StreamConfiguration.STANDARD,
            StreamConfiguration.STANDARD, new Test[0], null, "-Xmx256m -Xss64m", "Main", null,
            TokenChecker.class.getCanonicalName(), "", new String[0], null, "", true, null, null, false, false,
            "TaskClass.template");

    /**
     * Makes the project a CHelper project: registers its settings, starts the listeners (once) and
     * makes sure the tester library and the code templates are in place.
     */
    public static void activate(Project project, ProjectData configuration) {
        eligibleProjects.put(project, configuration);
        CHelperProjectService service = project.getService(CHelperProjectService.class);
        if (service.markActivated()) {
            Disposer.register(service, () -> eligibleProjects.remove(project));
            AutoSwitcher.install(project, service);
            net.egork.chelper.TaskListener.of(project).install(body -> ChromeParser.receive(project, body));
        }
        ensureLibrary(project);
        CodeGenerationUtilities.moveTemplatesToTheirDirectory(project);
        if (configuration.isKotlin()) {
            CodeGenerationUtilities.createKotlinTaskClassTemplateIfNeeded(project, CodeGenerationUtilities.KOTLIN_TEMPLATE);
        } else {
            CodeGenerationUtilities.createTaskClassTemplateIfNeeded(project, null);
        }
        CodeGenerationUtilities.createCheckerClassTemplateIfNeeded(project);
        CodeGenerationUtilities.createTestCaseClassTemplateIfNeeded(project);
    }

    public static PsiElement getPsiElement(Project project, String classFQN) {
        return JavaPsiFacade.getInstance(project).findClass(classFQN, GlobalSearchScope.allScope(project));
    }

    private static void ensureLibrary(final Project project) {
        final ProjectData data = Utilities.getData(project);
        if (data.libraryVersion == ProjectData.CURRENT_LIBRARY_VERSION) {
            // a copy made for a Gradle/Maven build has to follow plugin updates
            String path = getRuntimeJarPath();
            String basePath = project.getBasePath();
            if (path != null && basePath != null && new File(basePath, "lib/chelper-runtime.jar").isFile()) {
                copyRuntimeJar(project, path);
            }
            return;
        }
        fixLibrary(project);
        data.completeMigration(project);
    }

    /**
     * @return path of the jar with the tester, checkers and task model; it is self-contained
     */
    public static String getRuntimeJarPath() {
        return PathManager.getJarPathForClass(NewTester.class);
    }

    public static void fixLibrary(final Project project) {
        final String path = getRuntimeJarPath();
        if (path == null) {
            return;
        }
        final boolean[] hasExternalModules = new boolean[1];
        ApplicationManager.getApplication().runWriteAction(new Runnable() {
            public void run() {
                LibraryTable table = LibraryTablesRegistrar.getInstance().getLibraryTable(project);
                Library library = table.getLibraryByName("CHelper");
                if (library == null) {
                    library = table.createLibrary("CHelper");
                }
                Library.ModifiableModel libraryModel = library.getModifiableModel();
                for (String url : libraryModel.getUrls(OrderRootType.CLASSES)) {
                    libraryModel.removeRoot(url, OrderRootType.CLASSES);
                }
                libraryModel.addRoot(VfsUtil.getUrlForLibraryRoot(new File(path)), OrderRootType.CLASSES);
                libraryModel.commit();
                for (Module module : ModuleManager.getInstance(project).getModules()) {
                    if (ExternalSystemModulePropertyManager.getInstance(module).getExternalSystemId() != null) {
                        // Gradle or Maven owns the dependencies of this module and would drop the library on sync
                        hasExternalModules[0] = true;
                        continue;
                    }
                    ModifiableRootModel model = ModuleRootManager.getInstance(module).getModifiableModel();
                    if (model.findLibraryOrderEntry(library) == null) {
                        model.addLibraryEntry(library);
                        model.commit();
                    } else {
                        model.dispose();
                    }
                }
            }
        });
        if (hasExternalModules[0]) {
            copyRuntimeJar(project, path);
        }
    }

    /**
     * For Gradle/Maven projects the tester classes are added to the classpath when a task is run. To write
     * custom checkers or test generators the build needs them at compile time too, so a copy is kept in
     * lib/chelper-runtime.jar for the build file to refer to.
     */
    private static void copyRuntimeJar(Project project, String path) {
        String basePath = project.getBasePath();
        if (basePath == null) {
            return;
        }
        try {
            File source = new File(path);
            File target = new File(basePath, "lib/chelper-runtime.jar");
            if (!source.isFile() || (target.isFile() && target.length() == source.length())) {
                return;
            }
            Files.createDirectories(target.getParentFile().toPath());
            Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            LocalFileSystem.getInstance().refreshAndFindFileByIoFile(target);
        } catch (IOException e) {
            Messenger.publishMessage("Could not copy the tester library to lib/chelper-runtime.jar: " + e.getMessage(),
                    NotificationType.WARNING);
        }
    }

    public static boolean isEligible(DataContext dataContext) {
        Project project = getProject(dataContext);
        return project != null && eligibleProjects.containsKey(project);
    }

    public static boolean isEligible(Project project) {
        return project != null && eligibleProjects.containsKey(project);
    }

    public static Project getProject(DataContext dataContext) {
        return PlatformDataKeys.PROJECT.getData(dataContext);
    }

    public static void updateDefaultTask(Task task) {
        if (task != null) {
            defaultConfiguration = new Task(null, task.testType, task.input, task.output, new Test[0], null,
                    task.vmArgs, task.mainClass, null, TokenChecker.class.getCanonicalName(), "", new String[0], null,
                    task.contestName, task.truncate, null, null, task.includeLocale, task.failOnOverflow, task.template);
        }
    }

    public static Task getDefaultTask() {
        return defaultConfiguration;
    }

    public static ProjectData getData(Project project) {
        return eligibleProjects.get(project);
    }

    public static void openElement(Project project, PsiElement element) {
        if (element instanceof PsiClass) {
            element = element.getContainingFile();
        }
        if (element instanceof PsiFile) {
            VirtualFile virtualFile = ((PsiFile) element).getVirtualFile();
            if (virtualFile == null) {
                return;
            }
            FileEditorManager.getInstance(project).openFile(virtualFile, true);
        }
    }

    public static Point getLocation(Project project, Dimension size) {
        JComponent component = WindowManager.getInstance().getIdeFrame(project).getComponent();
        Point center = component.getLocationOnScreen();
        center.x += component.getWidth() / 2;
        center.y += component.getHeight() / 2;
        center.x -= size.getWidth() / 2;
        center.y -= size.getHeight() / 2;
        return center;
    }

    public static RunnerAndConfigurationSettings createConfiguration(Task task, boolean setActive, Project project) {
        RunManager manager = RunManager.getInstance(project);
        RunnerAndConfigurationSettings old = manager.findConfigurationByName(task.name);
        if (old != null) {
            manager.removeConfiguration(old);
        }
        ConfigurationFactory factory = ConfigurationTypeUtil.findConfigurationType(TaskConfigurationType.class)
                .getConfigurationFactories()[0];
        // a task that is on disk already is left as it is
        String taskFile = TaskUtilities.getTaskFileLocation(task.location, task.name);
        java.io.File file = taskFile == null ? null : FileUtilities.ioFile(project, taskFile);
        if (file != null && !file.isFile()) {
            FileUtilities.saveTask(project, task);
        }
        RunnerAndConfigurationSettings configuration = manager.createConfiguration(
                new TaskConfiguration(task.name, project, task, factory), factory);
        manager.addConfiguration(configuration);
        if (setActive) {
            manager.setSelectedConfiguration(configuration);
        }
        return configuration;
    }

    public static void addProjectData(Project project, ProjectData data) {
        eligibleProjects.put(project, data);
    }

    public static Image iconToImage(Icon icon) {
        if (icon instanceof ImageIcon) {
            return ((ImageIcon) icon).getImage();
        } else {
            int w = icon.getIconWidth();
            int h = icon.getIconHeight();
            BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = image.createGraphics();
            icon.paintIcon(null, g, 0, 0);
            g.dispose();
            return image;
        }
    }


    public static String getSimpleName(String className) {
        int position = className.lastIndexOf('.');
        if (position != -1) {
            className = className.substring(position + 1);
        }
        return className;
    }

    public static boolean isSupported(RunConfiguration configuration) {
        return configuration instanceof TaskConfiguration;
    }
}
