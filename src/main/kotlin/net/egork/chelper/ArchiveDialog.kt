package net.egork.chelper

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel

/**
 * Archiving a contest: pick the contest, then say for each of its tasks what happens to it.
 *
 * @param contests the tasks of each contest, as (what to show, the task)
 * @param actions what can be done with a task, the first being "leave it alone"
 * @param defaultAction what is preselected for every task
 */
class ArchiveDialog<T>(
    project: Project,
    private val contests: Map<String, List<Pair<String, T>>>,
    initialContest: String?,
    private val actions: List<String>,
    private val defaultAction: Int,
) : DialogWrapper(project) {
    private val contest = ComboBox(contests.keys.toTypedArray())
    private val all = ComboBox((listOf("") + actions).toTypedArray())
    private val tasks = JPanel(GridBagLayout())
    private val choices = ArrayList<Pair<T, ComboBox<String>>>()

    init {
        title = "Archive Contest"
        // contest names come from the browser: text, never markup
        contest.renderer = object : SimpleListCellRenderer<String>() {
            override fun customize(list: JList<out String>, value: String?, index: Int, selected: Boolean, hasFocus: Boolean) {
                putClientProperty("html.disable", true)
                text = value ?: ""
            }
        }
        setOKButtonText("Apply")
        if (initialContest != null && contests.containsKey(initialContest)) {
            contest.selectedItem = initialContest
        }
        contest.addActionListener { showTasks() }
        all.addActionListener {
            val index = all.selectedIndex - 1
            if (index >= 0) {
                choices.forEach { it.second.selectedIndex = index }
            }
        }
        showTasks()
        init()
    }

    private fun showTasks() {
        tasks.removeAll()
        choices.clear()
        all.selectedIndex = 0
        val constraints = GridBagConstraints()
        constraints.insets = JBUI.insets(2, 0, 2, 12)
        constraints.anchor = GridBagConstraints.WEST
        val list = contests[contest.selectedItem as String?] ?: emptyList()
        for ((row, task) in list.withIndex()) {
            constraints.gridy = row
            constraints.gridx = 0
            constraints.weightx = 1.0
            constraints.fill = GridBagConstraints.HORIZONTAL
            val label = JBLabel(task.first)
            label.putClientProperty("html.disable", true)
            tasks.add(label, constraints)
            constraints.gridx = 1
            constraints.weightx = 0.0
            constraints.fill = GridBagConstraints.NONE
            val choice = ComboBox(actions.toTypedArray())
            choice.selectedIndex = defaultAction
            tasks.add(choice, constraints)
            choices.add(task.second to choice)
        }
        tasks.revalidate()
        tasks.repaint()
    }

    override fun createCenterPanel(): JComponent {
        val top = JPanel(GridBagLayout())
        val constraints = GridBagConstraints()
        constraints.insets = JBUI.insets(2, 0, 2, 12)
        constraints.anchor = GridBagConstraints.WEST
        constraints.gridy = 0
        constraints.gridx = 0
        top.add(JBLabel("Contest:"), constraints)
        constraints.gridx = 1
        constraints.weightx = 1.0
        constraints.fill = GridBagConstraints.HORIZONTAL
        top.add(contest, constraints)
        constraints.gridy = 1
        constraints.gridx = 0
        constraints.weightx = 0.0
        constraints.fill = GridBagConstraints.NONE
        top.add(JBLabel("All tasks:"), constraints)
        constraints.gridx = 1
        top.add(all, constraints)

        val holder = JPanel(BorderLayout())
        holder.add(tasks, BorderLayout.NORTH)
        val scroll = JBScrollPane(holder)
        scroll.border = JBUI.Borders.emptyTop(8)
        scroll.preferredSize = Dimension(JBUI.scale(480), JBUI.scale(260))
        val panel = JPanel(BorderLayout())
        panel.add(top, BorderLayout.NORTH)
        panel.add(scroll, BorderLayout.CENTER)
        return panel
    }

    override fun getPreferredFocusedComponent(): JComponent = contest

    /** Switches to another contest, as picking it in the list does. */
    fun selectContest(name: String) {
        contest.selectedItem = name
    }

    /** Sets the action of every task, as the "All tasks" list does. */
    fun setAll(action: Int) {
        all.selectedIndex = action + 1
    }

    /** Sets the action of one task of the contest shown. */
    fun setAction(task: T, action: Int) {
        choices.first { it.first == task }.second.selectedIndex = action
    }

    /** What was chosen for each task of the selected contest, as indices into the actions. */
    fun chosen(): List<Pair<T, Int>> = choices.map { it.first to it.second.selectedIndex }

    companion object {
        const val NO_CONTEST = "(no contest)"

        /**
         * Shows the dialog.
         *
         * @return the tasks to act on with the index of the action for each, or null if cancelled
         */
        @JvmStatic
        fun <T> ask(project: Project, contests: Map<String, List<Pair<String, T>>>, initialContest: String?,
                    actions: List<String>, defaultAction: Int): List<Pair<T, Int>>? {
            val dialog = ArchiveDialog(project, contests, initialContest, actions, defaultAction)
            return if (dialog.showAndGet()) dialog.chosen().filter { it.second != 0 } else null
        }
    }
}
