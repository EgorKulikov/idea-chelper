package net.egork.chelper.rust

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.CollectionListModel
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Font
import java.awt.GridLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTextArea
import javax.swing.ListSelectionModel

/** Edit Task for a Rust task: its description, how tests are read, and what checks its answers. */
class RustEditTaskDialog(project: Project, private val settings: RustTaskSettings.Settings) : DialogWrapper(project) {
    private val name = JBTextField(settings.name, 30)
    private val group = JBTextField(settings.group, 30)
    private val url = JBTextField(settings.url, 30)
    private val timeLimit = JBTextField(settings.timeLimit.toString(), 8)
    private val testType = ComboBox(RustTaskSettings.TEST_TYPE_NAMES.toTypedArray())
    private val interactive = JBCheckBox("Interactive task", settings.interactive)
    private val checker = ComboBox(settings.checkers.toTypedArray())
    private val interactor = ComboBox(settings.interactors.toTypedArray())

    // for a task that takes its parts from files: a part that is there stays, one that is ticked is created
    private val parts = LinkedHashMap<RustTaskSettings.Part, JBCheckBox>().also { boxes ->
        for (part in listOf(RustTaskSettings.Part.CHECKER, RustTaskSettings.Part.INTERACTOR, RustTaskSettings.Part.EXTRA_TESTS)) {
            val box = JBCheckBox("${part.title} of its own (src/${part.file})", part in settings.parts)
            box.isEnabled = part !in settings.parts
            boxes[part] = box
        }
    }

    init {
        title = "Edit Task"
        val type = RustTaskSettings.TEST_TYPES.indexOf(settings.testType)
        if (type == -1) {
            testType.isEnabled = false
            testType.toolTipText = "main.rs has no TEST_TYPE constant"
        } else {
            testType.selectedIndex = type
        }
        settings.checker?.let { checker.selectedItem = it }
        settings.interactor?.let { interactor.selectedItem = it }
        checker.isEnabled = settings.checkers.size > 1
        interactor.isEnabled = settings.interactors.size > 1
        interactive.addActionListener { showKind() }
        showKind()
        init()
    }

    private fun showKind() {
        checker.isVisible = !interactive.isSelected
        interactor.isVisible = interactive.isSelected
        parts[RustTaskSettings.Part.CHECKER]?.isVisible = !interactive.isSelected
        parts[RustTaskSettings.Part.INTERACTOR]?.isVisible = interactive.isSelected
    }

    override fun getPreferredFocusedComponent(): JComponent = name

    override fun doValidate(): ValidationInfo? = when {
        name.text.isBlank() -> ValidationInfo("Enter the name of the task", name)
        timeLimit.text.trim().toLongOrNull()?.let { it > 0 } != true -> ValidationInfo("Time limit in milliseconds", timeLimit)
        else -> null
    }

    override fun createCenterPanel(): JComponent {
        val form = FormBuilder.createFormBuilder()
            .addLabeledComponent("Name:", name)
            .addLabeledComponent("Contest:", group)
            .addLabeledComponent("Problem page:", url)
            .addLabeledComponent("Time limit, ms:", timeLimit)
            .addLabeledComponent("Test type:", testType)
            .addComponent(interactive)
        if (settings.usesParts) {
            for (box in parts.values) {
                form.addComponent(box)
            }
        } else {
            form.addLabeledComponent("Checker:", checker).addLabeledComponent("Interactor:", interactor)
        }
        return form.panel
    }

    /** Ticks a part to be created, as the user would. */
    fun tick(part: RustTaskSettings.Part) {
        parts[part]?.isSelected = true
    }

    /** The settings as edited. */
    fun result(): RustTaskSettings.Settings {
        settings.name = name.text.trim()
        settings.group = group.text.trim()
        settings.url = url.text.trim()
        settings.timeLimit = timeLimit.text.trim().toLongOrNull() ?: settings.timeLimit
        if (testType.isEnabled) {
            settings.testType = RustTaskSettings.TEST_TYPES[testType.selectedIndex]
        }
        settings.interactive = interactive.isSelected
        (checker.selectedItem as String?)?.let { settings.checker = it }
        (interactor.selectedItem as String?)?.let { settings.interactor = it }
        if (settings.usesParts) {
            settings.create = parts.filter { (part, box) -> box.isVisible && box.isSelected && part !in settings.parts }.keys
        }
        return settings
    }
}

/** Edit Tests for a Rust task: the list of tests, and the input and expected answer of the selected one. */
class RustEditTestsDialog(project: Project, tests: List<RustTaskSettings.TestData>) : DialogWrapper(project) {
    private val tests = ArrayList(tests)
    private val model = CollectionListModel<String>()
    private val list = JBList(model)
    private val input = JTextArea()
    private val answer = JTextArea()
    private val active = JBCheckBox("Active")
    private val hasAnswer = JBCheckBox("Has expected answer")
    private var shown = -1

    init {
        title = "Edit Tests"
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.addListSelectionListener {
            if (!it.valueIsAdjusting) {
                show(list.selectedIndex)
            }
        }
        hasAnswer.addActionListener { answer.isEnabled = hasAnswer.isSelected }
        refill()
        if (this.tests.isNotEmpty()) {
            list.selectedIndex = 0
        } else {
            show(-1)
        }
        init()
    }

    private fun refill() {
        model.replaceAll(tests.map { "Test ${it.name ?: "(new)"}" + if (it.active) "" else " (off)" })
    }

    /** Takes what is in the editors back into the test they show. */
    private fun store() {
        val test = tests.getOrNull(shown) ?: return
        test.input = input.text
        test.answer = if (hasAnswer.isSelected) answer.text else null
        test.active = active.isSelected
    }

    private fun show(index: Int) {
        store()
        shown = index
        val test = tests.getOrNull(index)
        input.text = test?.input ?: ""
        answer.text = test?.answer ?: ""
        active.isSelected = test?.active ?: true
        hasAnswer.isSelected = test?.answer != null
        for (component in listOf(input, active, hasAnswer)) {
            component.isEnabled = test != null
        }
        answer.isEnabled = test?.answer != null
    }

    private fun add() {
        store()
        tests.add(RustTaskSettings.TestData("", "", true))
        refill()
        list.selectedIndex = tests.size - 1
    }

    private fun remove() {
        val index = list.selectedIndex
        if (index == -1) {
            return
        }
        shown = -1
        tests.removeAt(index)
        refill()
        if (tests.isNotEmpty()) {
            list.selectedIndex = minOf(index, tests.size - 1)
        } else {
            show(-1)
        }
    }

    override fun createCenterPanel(): JComponent {
        val font = Font(Font.MONOSPACED, Font.PLAIN, JBUI.Fonts.label().size)
        input.font = font
        answer.font = font
        val buttons = JPanel(GridLayout(1, 2, JBUI.scale(4), 0))
        buttons.add(JButton("Add").also { it.addActionListener { add() } })
        buttons.add(JButton("Remove").also { it.addActionListener { remove() } })
        val left = JPanel(BorderLayout(0, JBUI.scale(4)))
        left.add(JBScrollPane(list), BorderLayout.CENTER)
        left.add(buttons, BorderLayout.SOUTH)
        left.preferredSize = Dimension(JBUI.scale(160), JBUI.scale(360))

        fun editor(title: String, area: JTextArea, extra: JComponent?): JComponent {
            val panel = JPanel(BorderLayout(0, JBUI.scale(2)))
            val header = JPanel(BorderLayout())
            header.add(JBLabel(title), BorderLayout.WEST)
            extra?.let { header.add(it, BorderLayout.EAST) }
            panel.add(header, BorderLayout.NORTH)
            panel.add(JBScrollPane(area), BorderLayout.CENTER)
            return panel
        }
        val editors = JPanel(GridLayout(1, 2, JBUI.scale(8), 0))
        editors.add(editor("Input:", input, active))
        editors.add(editor("Expected answer:", answer, hasAnswer))
        editors.preferredSize = Dimension(JBUI.scale(560), JBUI.scale(360))

        val panel = JPanel(BorderLayout(JBUI.scale(8), 0))
        panel.add(left, BorderLayout.WEST)
        panel.add(editors, BorderLayout.CENTER)
        return panel
    }

    /** The tests as edited. */
    fun result(): List<RustTaskSettings.TestData> {
        store()
        return tests
    }

    // for tests of the dialog
    fun select(index: Int) {
        list.selectedIndex = index
    }

    fun edit(inputText: String, answerText: String?, isActive: Boolean) {
        input.text = inputText
        hasAnswer.isSelected = answerText != null
        answer.text = answerText ?: ""
        active.isSelected = isActive
    }

    fun addTest() = add()

    fun removeTest() = remove()
}
