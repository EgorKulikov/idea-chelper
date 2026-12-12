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
public class FileSelector extends JPanel {
    private final JTextField textField;
    private JButton button;

    public FileSelector(final Project project, String initialValue, String extension) {
        this(project, initialValue, extension, false);
    }

    public FileSelector(final Project project, String initialValue, final String extension, final boolean allowAllFiles) {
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
                PathChooserDialog dialog = FileChooserFactory.getInstance().createPathChooser(files(project, extension, allowAllFiles), project, FileSelector.this);
                VirtualFile toSelect = allowAllFiles ? VfsUtil.findFileByIoFile(new File(textField.getText()), false) : ProjectUtil.guessProjectDir(project).findFileByRelativePath(textField.getText());
                if (toSelect == null) {
                    toSelect = ProjectUtil.guessProjectDir(project);
                }
                dialog.choose(toSelect, new Consumer<List<VirtualFile>>() {
                    public void consume(List<VirtualFile> virtualFiles) {
                        if (virtualFiles.size() == 1) {
                            String path = allowAllFiles ? virtualFiles.get(0).getPath() : FileUtilities.getRelativePath(ProjectUtil.guessProjectDir(project), virtualFiles.get(0));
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

    /** Files with the extension, and only those of the project unless any file may be chosen. */
    private static FileChooserDescriptor files(Project project, String extension, boolean allowAllFiles) {
        FileChooserDescriptor descriptor = new FileChooserDescriptor(true, false, false, false, false, false)
                .withFileFilter(file -> extension.equals(file.getExtension()));
        VirtualFile root = ProjectUtil.guessProjectDir(project);
        return allowAllFiles || root == null ? descriptor : descriptor.withRoots(root);
    }
}
