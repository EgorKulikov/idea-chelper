package net.egork.chelper.submit

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.JBColor
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import net.egork.chelper.rust.RustWorkspace
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTextArea
import javax.swing.SwingConstants

/**
 * The Submissions tool window: a card per submission, newest on top, tinted by how it went.
 */
class SubmissionsToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun shouldBeAvailable(project: Project): Boolean {
        val base = project.basePath ?: return false
        return File(base, "chelper.properties").isFile || RustWorkspace.of(project) != null
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = SubmissionsPanel(project)
        val content = ContentFactory.getInstance().createContent(panel, "", false)
        Disposer.register(content) { panel.dispose() }
        toolWindow.contentManager.addContent(content)
    }
}

private val ACCEPTED_COLOR = JBColor(Color(0xDD, 0xF2, 0xDD), Color(0x2D, 0x47, 0x32))
private val REJECTED_COLOR = JBColor(Color(0xF9, 0xDE, 0xDC), Color(0x55, 0x30, 0x30))
private val PENDING_COLOR = JBColor(Color(0xFB, 0xF2, 0xCC), Color(0x4D, 0x45, 0x28))

internal fun tint(outcome: Outcome): Color = when (outcome) {
    Outcome.ACCEPTED -> ACCEPTED_COLOR
    Outcome.REJECTED, Outcome.FAILED -> REJECTED_COLOR
    else -> PENDING_COLOR
}

private class SubmissionsPanel(private val project: Project) : JPanel(BorderLayout()) {
    private val submissions = Submissions.of(project)
    private val cards = JPanel()
    private val expanded = HashSet<Submission>()
    private val listener: () -> Unit = {
        ApplicationManager.getApplication().invokeLater({ rebuild() }, project.disposed)
    }

    init {
        cards.layout = BoxLayout(cards, BoxLayout.Y_AXIS)
        cards.border = JBUI.Borders.empty(6)
        cards.isOpaque = false
        val holder = JPanel(BorderLayout())
        holder.add(cards, BorderLayout.NORTH)
        val scroll = JBScrollPane(holder)
        scroll.border = JBUI.Borders.empty()
        add(scroll, BorderLayout.CENTER)

        val group = DefaultActionGroup()
        group.add(object : ToggleAction("Play Sound When Judged", null, AllIcons.Debugger.MuteBreakpoints) {
            override fun isSelected(e: AnActionEvent) = !submissions.sound

            override fun setSelected(e: AnActionEvent, state: Boolean) {
                submissions.sound = !state
            }

            override fun update(e: AnActionEvent) {
                super.update(e)
                e.presentation.text = if (submissions.sound) "Mute the Verdict Sound" else "Unmute the Verdict Sound"
            }

            override fun getActionUpdateThread() = ActionUpdateThread.BGT
        })
        group.add(object : AnAction("Clear Judged Submissions", null, AllIcons.Actions.GC) {
            override fun actionPerformed(e: AnActionEvent) = submissions.clearFinished()

            override fun getActionUpdateThread() = ActionUpdateThread.BGT
        })
        val toolbar = ActionManager.getInstance().createActionToolbar("CHelperSubmissions", group, false)
        toolbar.targetComponent = this
        add(toolbar.component, BorderLayout.WEST)

        submissions.addListener(listener)
        rebuild()
    }

    fun dispose() {
        submissions.removeListener(listener)
    }

    private fun rebuild() {
        cards.removeAll()
        val all = submissions.submissions
        expanded.retainAll(all.toSet())
        if (all.isEmpty()) {
            val empty = JBLabel("No submissions yet. Submit Solution (Alt+F9) sends the current task.")
            empty.foreground = UIUtil.getContextHelpForeground()
            empty.border = JBUI.Borders.empty(8)
            cards.add(empty)
        }
        for (submission in all) {
            val card = card(submission)
            card.alignmentX = Component.LEFT_ALIGNMENT
            cards.add(card)
            cards.add(Box.createVerticalStrut(JBUI.scale(6)))
        }
        cards.revalidate()
        cards.repaint()
    }

    private fun card(submission: Submission): JComponent {
        val outcome = submission.outcome()
        val card = object : JPanel(BorderLayout(0, JBUI.scale(2))) {
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = tint(outcome)
                val arc = JBUI.scale(10)
                g2.fillRoundRect(0, 0, width, height, arc, arc)
                g2.dispose()
            }

            override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)
        }
        card.isOpaque = false
        card.border = JBUI.Borders.empty(6, 10)

        val header = JPanel(BorderLayout(JBUI.scale(8), 0))
        header.isOpaque = false
        val name = JBLabel(submission.task)
        // names and statuses come from the browser and from the judge: text, never markup
        name.putClientProperty("html.disable", true)
        name.font = name.font.deriveFont(Font.BOLD)
        header.add(name, BorderLayout.CENTER)
        val time = JBLabel(formatTime(submission.time), SwingConstants.RIGHT)
        time.foreground = UIUtil.getContextHelpForeground()
        header.add(time, BorderLayout.EAST)
        card.add(header, BorderLayout.NORTH)

        val status = JBLabel(submission.status.ifBlank { if (submission.login) "Logging in" else "Submitting" })
        status.putClientProperty("html.disable", true)
        if (!outcome.isFinal) {
            status.icon = AllIcons.Process.Step_1
        }
        card.add(status, BorderLayout.CENTER)

        val links = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(10), 0))
        links.isOpaque = false
        links.border = JBUI.Borders.emptyLeft(-10)
        submission.submissionUrl?.takeIf { Web.isWebAddress(it) }?.let { url ->
            links.add(ActionLink("Submission") { BrowserUtil.browse(url) })
        }
        if (Web.isWebAddress(submission.problemUrl)) {
            links.add(ActionLink(if (submission.login) "Judge" else "Problem") { BrowserUtil.browse(submission.problemUrl) })
        }
        if (submission.log.isNotBlank()) {
            links.add(ActionLink(if (submission in expanded) "Hide output" else "Output") {
                if (!expanded.remove(submission)) {
                    expanded.add(submission)
                }
                rebuild()
            })
        }
        links.add(ActionLink(if (outcome.isFinal) "Remove" else "Stop") { submissions.remove(submission) })
        val bottom = JPanel(BorderLayout())
        bottom.isOpaque = false
        bottom.add(links, BorderLayout.NORTH)
        if (submission in expanded) {
            val log = JTextArea(submission.log.trimEnd())
            log.isEditable = false
            log.isOpaque = false
            log.font = Font(Font.MONOSPACED, Font.PLAIN, UIUtil.getLabelFont().size - 1)
            log.border = JBUI.Borders.emptyTop(4)
            bottom.add(log, BorderLayout.CENTER)
        }
        card.add(bottom, BorderLayout.SOUTH)
        return card
    }

    private fun formatTime(time: Long): String {
        val date = Date(time)
        val day = SimpleDateFormat("yyyy-MM-dd")
        return if (day.format(date) == day.format(Date())) {
            SimpleDateFormat("HH:mm:ss").format(date)
        } else {
            SimpleDateFormat("d MMM HH:mm").format(date)
        }
    }
}
