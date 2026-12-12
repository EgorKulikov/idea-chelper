package net.egork.chelper.rust

import com.intellij.openapi.project.Project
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

/**
 * Edit CHelper Project Settings for a Rust or C++ project: what chelper.properties holds.
 *
 * @param starterNeeded for a project that is not set up yet: whether it lacks what tasks of that language
 * are made from. The language can be chosen then, and what a new project needs is offered by it.
 */
class RustSettingsDialog(project: Project, private val settings: RustSettings,
                         private val hasTasks: Boolean = false,
                         offerStarter: Boolean = false,
                         private val starterNeeded: ((Language) -> Boolean)? = null) : DialogWrapper(project) {
    private val languages = com.intellij.openapi.ui.ComboBox(Language.values()).also { it.selectedItem = settings.language }
    private val chosen: Language get() = languages.selectedItem as Language
    private var offerStarter = starterNeeded?.invoke(settings.language) ?: offerStarter
    private val cargoLabel = JBLabel()

    private val tasks = JBTextField(settings.tasksDirectory, 30)
    private val templates = JBTextField(settings.templatesDirectory, 30)
    private val archive = JBTextField(settings.archiveDirectory, 30)
    private val output = JBTextField(settings.outputFile, 30)
    private val unitTests = JBCheckBox("Archive tasks with their tests", settings.enableUnitTests)
    private val tests = JBTextField(settings.testDirectory, 30)
    private val cargo = JBTextField(settings.cargoArguments, 30)
    private val memory = JBTextField(settings.memoryLimit.toString(), 30)
    private val submitter = JBTextField(settings.submitterCommand, 30)
    private val language = JBTextField(settings.submitLanguage, 30)

    // for a project that has no templates yet, see RustStarter
    private val starter = JBCheckBox("", offerStarter)

    /** What depends on the language: the labels, and the defaults that were not changed. */
    private fun languageChosen(before: Language) {
        val now = chosen
        if (output.text == before.outputFile) {
            output.text = now.outputFile
        }
        if (language.text == before.submitLanguage) {
            language.text = now.submitLanguage
        }
        cargoLabel.text = when (now) {
            Language.CPP -> "Arguments for configuring with cmake:"
            Language.PYTHON -> "Python command (empty for python3, on Windows python):"
            Language.RUST -> "Arguments for cargo run:"
        }
        starter.text = when (now) {
            Language.CPP -> "Create the templates, the tester, the inliner and CMakeLists.txt"
            Language.PYTHON -> "Create the templates and tools/chelper.py, which tests a task and writes its submission"
            Language.RUST -> "Create the templates, the library (input, output), the tester and Cargo.toml"
        }
        if (now != Language.RUST && tests.text.isBlank()) {
            // where the tools of a new project look for them when this is switched on
            tests.text = "library_tests"
        }
        starterNeeded?.let {
            offerStarter = it(now)
            starter.isVisible = offerStarter
            starter.isSelected = offerStarter
        }
    }

    /** Whether what a new project needs is to be created. */
    val createStarter: Boolean get() = offerStarter && starter.isSelected

    init {
        title = "CHelper Project Settings"
        tests.isEnabled = unitTests.isSelected
        unitTests.addActionListener { tests.isEnabled = unitTests.isSelected }
        var before = settings.language
        languageChosen(before)
        languages.addActionListener {
            languageChosen(before)
            before = chosen
        }
        init()
    }

    override fun doValidate(): ValidationInfo? {
        for (field in listOf(tasks, templates, archive, output)) {
            if (!RustSettings.isInside(field.text)) {
                return ValidationInfo("A path inside the project, such as a/b", field)
            }
        }
        return when {
            // the tasks are crates the workspace manifest names by their path: they do not move by themselves
            hasTasks && RustSettings.normalized(tasks.text) != settings.tasksDirectory ->
                ValidationInfo("There are tasks in ${settings.tasksDirectory}: archive them first", tasks)
            unitTests.isSelected && !RustSettings.isInside(tests.text) -> ValidationInfo("A directory inside the project", tests)
            !RustSettings.isMemoryLimit(memory.text) ->
                ValidationInfo("A number of megabytes, 0 for no limit", memory)
            submitter.text.isBlank() -> ValidationInfo("The command that runs the submitter", submitter)
            else -> null
        }
    }

    override fun createCenterPanel(): JComponent = FormBuilder.createFormBuilder()
        .also { if (starterNeeded != null) it.addLabeledComponent("Language:", languages) }
        .addLabeledComponent("Tasks directory:", tasks)
        .addLabeledComponent("Templates directory:", templates)
        .addLabeledComponent("Archive directory:", archive)
        .addLabeledComponent("Submission file:", output)
        .addComponent(unitTests)
        .addLabeledComponent("Test directory:", tests)
        .addLabeledComponent(cargoLabel, cargo)
        .addLabeledComponent("Memory a solution may use, MB (0: no limit):", memory)
        .addLabeledComponent("Submitter command:", submitter)
        .addLabeledComponent("Submit language:", language)
        .also { if (offerStarter || starterNeeded != null) it.addComponent(starter) }
        .panel

    /** What is wrong with the fields, if anything. */
    fun problem(): String? = doValidate()?.message

    /** Chooses the language, as the user would. */
    fun choose(language: Language) {
        languages.selectedItem = language
    }

    /** Sets the fields as the user would. */
    fun fill(tasksDirectory: String, withTests: Boolean, testDirectory: String) {
        tasks.text = tasksDirectory
        unitTests.isSelected = withTests
        tests.text = testDirectory
    }

    /** Sets the memory a solution may use, as the user would type it. */
    fun fillMemory(text: String) {
        memory.text = text
    }

    /** The settings as edited. */
    fun result(): RustSettings {
        val edited = java.util.Properties()
        edited.setProperty("defaultDirectory", tasks.text)
        edited.setProperty("templatesDirectory", templates.text)
        edited.setProperty("archiveDirectory", archive.text)
        edited.setProperty("outputFile", output.text)
        edited.setProperty("enableUnitTests", unitTests.isSelected.toString())
        edited.setProperty("testDirectory", tests.text)
        edited.setProperty("inputExtension", settings.inputExtension)
        edited.setProperty("answerExtension", settings.answerExtension)
        edited.setProperty("memoryLimit", memory.text.trim())
        edited.setProperty(chosen.argumentsKey, cargo.text)
        edited.setProperty("submitterCommand", submitter.text)
        edited.setProperty(chosen.id + "SubmitLanguage", language.text)
        return RustSettings(edited, chosen)
    }
}

/**
 * The settings of a Rust task as a form: its description, how it is built and run, and the parts it may
 * get, the one it is interacted with among them (the Interactor choice). How its tests are read is settled
 * when the task is created and lives in its source from then on.
 *
 * @param createParts whether parts can be ticked to be created; otherwise the form only shows which are there
 */
class RustTaskForm(private val settings: RustTaskSettings.Settings, private val createParts: Boolean = true) {
    val name = JBTextField(settings.name, 30)
    private val group = JBTextField(settings.group, 30)
    private val url = JBTextField(settings.url, 30)
    val timeLimit = JBTextField(settings.timeLimit.toString(), 8)
    private val cpp = settings.language != Language.RUST
    private val python = settings.language == Language.PYTHON
    private val release = JBCheckBox(if (cpp) "Release build" else "Release build (cargo run --release)", settings.release)
    private val cargo = JBTextField(settings.cargoArguments, 30)

    // a part that is there stays, one that is ticked is created
    private val parts = LinkedHashMap<String, JBCheckBox>().also { boxes ->
        for (part in settings.available) {
            if (RustTaskSettings.Interaction.values().any { it.part == part && it in settings.interactions }) {
                // an interactor is chosen as the interaction of the task
                continue
            }
            val file = settings.partFiles[part] ?: (if (cpp) "$part.${settings.language.extension}" else "src/$part.rs")
            val box = JBCheckBox("${RustTaskSettings.title(part)} ($file)", part in settings.parts)
            box.isEnabled = createParts && part !in settings.parts
            boxes[part] = box
        }
    }

    private val interaction = InteractionChoice(settings.interactions, settings.interaction, settings.externalInteractor)

    val panel: JComponent = run {
        val form = FormBuilder.createFormBuilder()
            .addLabeledComponent("Name:", name)
            .addLabeledComponent("Contest:", group)
            .addLabeledComponent("Problem page:", url)
            .addLabeledComponent("Time limit, ms:", timeLimit)
            .addLabeledComponent("Interactor:", interaction.choice)
            .addLabeledComponent("Its command:", interaction.command)
        if (!python) {
            // Python has one way of being run
            form.addComponent(release)
        }
        if (!cpp) {
            form.addLabeledComponent("Arguments for cargo run:", cargo)
        }
        if (parts.isNotEmpty()) {
            form.addComponent(JBLabel(if (createParts) "Parts of the task:" else "Parts of the task (Edit Task adds one):"))
            for (box in parts.values) {
                form.addComponent(box)
            }
        }
        form.panel
    }

    fun validate(): ValidationInfo? = when {
        name.text.isBlank() -> ValidationInfo("Enter the name of the task", name)
        timeLimit.text.trim().toLongOrNull()?.let { it > 0 } != true -> ValidationInfo("Time limit in milliseconds", timeLimit)
        else -> interaction.validate()
    }

    fun isValid(): Boolean = validate() == null

    /** Calls the listener whenever something in the form is changed. */
    fun onChange(listener: () -> Unit) {
        val documents = object : com.intellij.ui.DocumentAdapter() {
            override fun textChanged(e: javax.swing.event.DocumentEvent) = listener()
        }
        for (field in listOf(name, group, url, timeLimit, cargo, interaction.command)) {
            field.document.addDocumentListener(documents)
        }
        interaction.choice.addActionListener { listener() }
        for (box in parts.values + release) {
            box.addActionListener { listener() }
        }
    }

    /** Sets the description, as the user would. */
    fun describe(name: String, timeLimit: String) {
        this.name.text = name
        this.timeLimit.text = timeLimit
    }

    /** Chooses how the task is interacted with, as the user would. */
    fun interact(interaction: RustTaskSettings.Interaction, command: String = "") {
        this.interaction.choice.selectedItem = interaction
        this.interaction.command.text = command
    }

    /** Ticks a part to be created, as the user would. */
    fun tick(part: String) {
        parts[part]?.takeIf { it.isEnabled }?.isSelected = true
    }

    /** Sets how the task is built, as the user would. */
    fun build(release: Boolean, cargoArguments: String) {
        this.release.isSelected = release
        cargo.text = cargoArguments
    }

    /** The settings as edited. */
    fun result(): RustTaskSettings.Settings {
        val edited = RustTaskSettings.Settings()
        edited.name = name.text.trim()
        edited.group = group.text.trim()
        edited.url = url.text.trim()
        edited.timeLimit = timeLimit.text.trim().toLongOrNull() ?: settings.timeLimit
        edited.release = release.isSelected
        edited.cargoArguments = cargo.text.trim()
        edited.language = settings.language
        edited.available = settings.available
        edited.parts = settings.parts
        edited.partFiles = settings.partFiles
        edited.interactions = settings.interactions
        edited.interaction = interaction.chosen()
        edited.externalInteractor = if (edited.interaction == RustTaskSettings.Interaction.EXTERNAL) interaction.command.text.trim() else ""
        edited.create = parts.filter { (part, box) -> box.isSelected && part !in settings.parts }.keys
        return edited
    }
}

/**
 * The interactor of a task as a choice: none, the console, a program of the problem setters with its
 * command, an interactor of one's own, or the one that runs the solution twice.
 */
class InteractionChoice(offered: List<RustTaskSettings.Interaction>, chosen: RustTaskSettings.Interaction, command: String) {
    val choice = com.intellij.openapi.ui.ComboBox((offered + chosen).distinct().sortedBy { it.ordinal }.toTypedArray())
    val command = JBTextField(command, 30)

    init {
        choice.selectedItem = chosen
        this.command.emptyText.text = "python3 interactor.py {input}, or a testing tool: python3 tool.py {solution}"
        this.command.isEnabled = chosen == RustTaskSettings.Interaction.EXTERNAL
        choice.addActionListener { this.command.isEnabled = chosen() == RustTaskSettings.Interaction.EXTERNAL }
    }

    fun chosen(): RustTaskSettings.Interaction = choice.selectedItem as RustTaskSettings.Interaction

    fun validate(): ValidationInfo? =
        if (chosen() == RustTaskSettings.Interaction.EXTERNAL && command.text.isBlank())
            ValidationInfo("The command that runs the program of the problem setters", command) else null
}

/** Edit Task for a Rust task: the [RustTaskForm] in a dialog. */
class RustEditTaskDialog(project: Project, settings: RustTaskSettings.Settings) : DialogWrapper(project) {
    val form = RustTaskForm(settings)

    init {
        title = "Edit Task"
        init()
    }

    override fun getPreferredFocusedComponent(): JComponent = form.name

    override fun doValidate(): ValidationInfo? = form.validate()

    override fun createCenterPanel(): JComponent = form.panel

    fun tick(part: String) = form.tick(part)

    fun result(): RustTaskSettings.Settings = form.result()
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
