package net.egork.chelper;

import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import net.egork.chelper.util.FileUtilities;
import net.egork.chelper.util.Utilities;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Properties;

/**
 * @author Egor Kulikov (kulikov@devexperts.com)
 */
public class ProjectData {
    public static final ProjectData DEFAULT = new ProjectData(
            "java.util.Scanner", "java.io.PrintWriter", "java.,javax.,com.sun.".split(","), "output", "",
            "archive/unsorted", "main", "lib/test", false, false, 0, true, false, "java");
    public static final int CURRENT_LIBRARY_VERSION = 3;

    public final String inputClass;
    public final String outputClass;
    public final String[] excludedPackages;
    public final String outputDirectory;
    public final String author;
    public final String archiveDirectory;
    public final String defaultDirectory;
    public final String testDirectory;
    public final boolean enableUnitTests;
    public final boolean failOnIntegerOverflowForNewTasks;
    public final int libraryVersion;
    // no longer used: failed tests are rerun from the test runner window
    public final boolean smartTesting;
    public final boolean extensionProposed;
    public final String language;

    // Submitting through https://github.com/EgorKulikov/submitter; edited in chelper.properties
    public String submitterCommand = "submitter";
    public String kotlinSubmitLanguage = "Kotlin";
    public String javaSubmitLanguage = "Java";

    /**
     * What the check for integer overflow leaves alone, edited in chelper.properties: prefixes of class
     * names, separated by commas ({@code lib.hash.,lib.Random}). For code that is meant to wrap.
     */
    public String overflowUnchecked = "";

    public ProjectData(String inputClass, String outputClass, String[] excludedPackages, String outputDirectory, String author, String archiveDirectory, String defaultDirectory, String testDirectory, boolean enableUnitTests, boolean failOnIntegerOverflowForNewTasks, int libraryVersion, boolean smartTesting, boolean extensionProposed, String language) {
        this.extensionProposed = extensionProposed;
        this.language = language == null ? "java" : language.trim().toLowerCase();
        this.inputClass = inputClass.trim();
        this.outputClass = outputClass.trim();
        this.excludedPackages = excludedPackages;
        this.outputDirectory = outputDirectory.trim();
        this.author = author.trim();
        this.archiveDirectory = archiveDirectory.trim();
        this.defaultDirectory = defaultDirectory.trim();
        this.testDirectory = testDirectory.trim();
        this.enableUnitTests = enableUnitTests;
        this.failOnIntegerOverflowForNewTasks = failOnIntegerOverflowForNewTasks;
        this.libraryVersion = libraryVersion;
        this.smartTesting = smartTesting;
    }

    public ProjectData(Properties properties) {
        inputClass = properties.getProperty("inputClass", DEFAULT.inputClass);
        outputClass = properties.getProperty("outputClass", DEFAULT.outputClass);
        excludedPackages = properties.getProperty("excludePackages", join(DEFAULT.excludedPackages)).split(",");
        outputDirectory = properties.getProperty("outputDirectory", DEFAULT.outputDirectory);
        author = properties.getProperty("author", DEFAULT.author);
        archiveDirectory = properties.getProperty("archiveDirectory", DEFAULT.archiveDirectory);
        defaultDirectory = properties.getProperty("defaultDirectory", DEFAULT.defaultDirectory);
        testDirectory = properties.getProperty("testDirectory", DEFAULT.testDirectory);
        enableUnitTests = Boolean.valueOf(properties.getProperty("enableUnitTests", Boolean.toString(DEFAULT.enableUnitTests)));
        failOnIntegerOverflowForNewTasks = Boolean.valueOf(properties.getProperty("failOnIntegerOverflowForNewTasks", Boolean.toString(DEFAULT.enableUnitTests)));
        libraryVersion = Integer.valueOf(properties.getProperty("libraryVersion",
                Boolean.valueOf(properties.getProperty("libraryMigrated", "false")) ? "1" : "0"));
        smartTesting = Boolean.valueOf(properties.getProperty("smartTesting", Boolean.toString(DEFAULT.smartTesting)));
        extensionProposed = Boolean.valueOf(properties.getProperty("extensionProposed", Boolean.toString(DEFAULT.extensionProposed)));
        language = properties.getProperty("language", DEFAULT.language).trim().toLowerCase();
        submitterCommand = properties.getProperty("submitterCommand", submitterCommand).trim();
        kotlinSubmitLanguage = properties.getProperty("kotlinSubmitLanguage", kotlinSubmitLanguage).trim();
        javaSubmitLanguage = properties.getProperty("javaSubmitLanguage", javaSubmitLanguage).trim();
        overflowUnchecked = properties.getProperty("overflowUnchecked", overflowUnchecked).trim();
    }

    /**
     * Carries over the settings that have no place in the settings dialog.
     */
    public ProjectData copySubmitSettings(ProjectData from) {
        if (from != null) {
            submitterCommand = from.submitterCommand;
            kotlinSubmitLanguage = from.kotlinSubmitLanguage;
            javaSubmitLanguage = from.javaSubmitLanguage;
            overflowUnchecked = from.overflowUnchecked;
        }
        return this;
    }

    /**
     * Settings for a project that has none yet, such that saving them as they are is enough to start:
     * tasks go to a package of the project's source root, the language is Kotlin if the project has Kotlin.
     */
    public static ProjectData defaultsFor(Project project) {
        VirtualFile base = ProjectUtil.guessProjectDir(project);
        java.util.List<VirtualFile> sources = new java.util.ArrayList<VirtualFile>();
        java.util.List<VirtualFile> tests = new java.util.ArrayList<VirtualFile>();
        if (base != null) {
            for (com.intellij.openapi.module.Module module : com.intellij.openapi.module.ModuleManager.getInstance(project).getModules()) {
                for (com.intellij.openapi.roots.ContentEntry entry : com.intellij.openapi.roots.ModuleRootManager.getInstance(module).getContentEntries()) {
                    for (com.intellij.openapi.roots.SourceFolder folder : entry.getSourceFolders()) {
                        VirtualFile file = folder.getFile();
                        if (file == null || file.equals(base) || !FileUtilities.isChild(base, file)
                                || folder.getRootType() instanceof org.jetbrains.jps.model.java.JavaResourceRootType) {
                            continue;
                        }
                        (folder.isTestSource() ? tests : sources).add(file);
                    }
                }
            }
        }
        boolean kotlin = named(sources, "kotlin") != null;
        if (!kotlin && named(sources, "java") == null) {
            try {
                kotlin = com.intellij.psi.JavaPsiFacade.getInstance(project).findClass("kotlin.Unit",
                        com.intellij.psi.search.GlobalSearchScope.allScope(project)) != null;
            } catch (RuntimeException e) {
                // the project is still being indexed: Java it is, the dialog has the choice
                if (e instanceof com.intellij.openapi.progress.ProcessCanceledException) {
                    throw e;
                }
            }
        }
        String language = kotlin ? "kotlin" : "java";
        VirtualFile source = named(sources, language);
        if (source == null && !sources.isEmpty()) {
            source = sources.get(0);
        }
        VirtualFile test = named(tests, language);
        if (test == null && !tests.isEmpty()) {
            test = tests.get(0);
        }
        String sourcePath = source == null ? null : FileUtilities.getRelativePath(base, source);
        String testPath = test == null ? null : FileUtilities.getRelativePath(base, test);
        return new ProjectData(DEFAULT.inputClass, DEFAULT.outputClass, DEFAULT.excludedPackages, DEFAULT.outputDirectory,
                DEFAULT.author, "archive", sourcePath == null ? DEFAULT.defaultDirectory : sourcePath + "/tasks",
                testPath != null ? testPath : sourcePath == null ? DEFAULT.testDirectory : sourcePath + "/tests",
                false, false, CURRENT_LIBRARY_VERSION, DEFAULT.smartTesting, DEFAULT.extensionProposed, language);
    }

    private static VirtualFile named(java.util.List<VirtualFile> roots, String name) {
        for (VirtualFile root : roots) {
            if (name.equals(root.getName())) {
                return root;
            }
        }
        return null;
    }

    public boolean isKotlin() {
        return "kotlin".equals(language);
    }

    /**
     * @return extension of newly created task files, with the dot
     */
    public String sourceExtension() {
        return isKotlin() ? ".kt" : ".java";
    }

    public static ProjectData load(Project project) {
        if (project == null) {
            return null;
        }
        VirtualFile root = ProjectUtil.guessProjectDir(project);
        if (root == null) {
            return null;
        }
        VirtualFile config = root.findChild("chelper.properties");
        if (config == null) {
            return null;
        }
        Properties properties = FileUtilities.loadProperties(config);
        if (properties == null) {
            return null;
        }
        return new ProjectData(properties);
    }

    public void save(final Project project) {
        ApplicationManager.getApplication().runWriteAction(new Runnable() {
            public void run() {
                if (project == null) {
                    return;
                }
                VirtualFile root = ProjectUtil.guessProjectDir(project);
                if (root == null) {
                    return;
                }
                try {
                    VirtualFile config = root.findOrCreateChildData(null, "chelper.properties");
                    Properties properties = new Properties();
                    properties.setProperty("inputClass", inputClass);
                    properties.setProperty("outputClass", outputClass);
                    properties.setProperty("excludePackages", join(excludedPackages));
                    properties.setProperty("outputDirectory", outputDirectory);
                    properties.setProperty("author", author);
                    properties.setProperty("archiveDirectory", archiveDirectory);
                    properties.setProperty("defaultDirectory", defaultDirectory);
                    properties.setProperty("testDirectory", testDirectory);
                    properties.setProperty("enableUnitTests", Boolean.toString(enableUnitTests));
                    properties.setProperty("failOnIntegerOverflowForNewTasks", Boolean.toString(failOnIntegerOverflowForNewTasks));
                    properties.setProperty("libraryVersion", Integer.toString(libraryVersion));
                    properties.setProperty("extensionProposed", Boolean.toString(extensionProposed));
                    properties.setProperty("language", language);
                    properties.setProperty("submitterCommand", submitterCommand);
                    properties.setProperty("kotlinSubmitLanguage", kotlinSubmitLanguage);
                    properties.setProperty("javaSubmitLanguage", javaSubmitLanguage);
                    if (!overflowUnchecked.isEmpty()) {
                        properties.setProperty("overflowUnchecked", overflowUnchecked);
                    }
                    OutputStream outputStream = config.getOutputStream(null);
                    properties.store(outputStream, "");
                    outputStream.close();
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }
        });
    }

    public static String join(String[] excludedPackages) {
        StringBuilder result = new StringBuilder();
        for (String aPackage : excludedPackages) {
            if (result.length() > 0) {
                result.append(',');
            }
            result.append(aPackage);
        }
        return result.toString();
    }

    public void completeMigration(Project project) {
        ProjectData newData = new ProjectData(inputClass, outputClass, excludedPackages, outputDirectory, author,
                archiveDirectory, defaultDirectory, testDirectory, enableUnitTests, failOnIntegerOverflowForNewTasks, CURRENT_LIBRARY_VERSION, smartTesting, extensionProposed, language).copySubmitSettings(this);
        newData.save(project);
        Utilities.addProjectData(project, newData);
    }

}
