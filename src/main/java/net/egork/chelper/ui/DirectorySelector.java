package net.egork.chelper.ui;

import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.PathChooserDialog;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.Consumer;
import net.egork.chelper.util.FileUtilities;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.File;
import java.util.List;

/**
 * @author Egor Kulikov (egorku@yandex-team.ru)
 */
public class DirectorySelector extends JPanel {
    private final JTextField textField;
    private JButton button;

    public DirectorySelector(final Project project, String initialValue) {
        this(project, initialValue, false);
    }

    public DirectorySelector(final Project project, String initialValue, final boolean allowAllDirectories) {
        super(new BorderLayout());
        textField = new JTextField(initialValue);
        button = new JButton("...") {
            @Override
            public Dimension getPreferredSize() {
                Dimension dimension = super.getPreferredSize();
                //noinspection SuspiciousNameCombination
                dimension.width = dimension.height;
                return dimension;
            }
        };
        button.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                PathChooserDialog dialog = FileChooserFactory.getInstance().createPathChooser(directories(project, allowAllDirectories), project, DirectorySelector.this);
                VirtualFile toSelect = allowAllDirectories ? VfsUtil.findFileByIoFile(new File(textField.getText()), false) : ProjectUtil.guessProjectDir(project).findFileByRelativePath(textField.getText());
                if (toSelect == null) {
                    toSelect = ProjectUtil.guessProjectDir(project);
                }
                dialog.choose(toSelect, new Consumer<List<VirtualFile>>() {
                    public void consume(List<VirtualFile> virtualFiles) {
                        if (virtualFiles.size() == 1) {
                            String path = allowAllDirectories ? virtualFiles.get(0).getPath() : FileUtilities.getRelativePath(ProjectUtil.guessProjectDir(project), virtualFiles.get(0));
                            if (path != null) {
                                textField.setText(path);
                            }
                        }
                    }
                });
            }
        });
        add(textField, BorderLayout.CENTER);
        add(button, BorderLayout.EAST);
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        textField.setEnabled(enabled);
        button.setEnabled(enabled);
    }

    public String getText() {
        return textField.getText();
    }

    /** Directories, and only those of the project unless any directory may be chosen. */
    private static FileChooserDescriptor directories(Project project, boolean allowAllDirectories) {
        FileChooserDescriptor descriptor = new FileChooserDescriptor(false, true, false, false, false, false);
        VirtualFile root = ProjectUtil.guessProjectDir(project);
        return allowAllDirectories || root == null ? descriptor : descriptor.withRoots(root);
    }
}
