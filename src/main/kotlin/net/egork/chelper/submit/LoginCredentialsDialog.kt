package net.egork.chelper.submit

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import javax.swing.JComponent

/** The caller hands Submissions a fresh password array to wipe in place. */
internal class LoginCredentials(val login: String, val password: CharArray)

internal class LoginCredentialsDialog(project: Project, judge: Judge, question: SubmitterOutput.Question,
                                      context: String? = null) : DialogWrapper(project) {
    private val login = JBTextField(30)
    private val password = JBPasswordField().apply { columns = 30 }
    private val message = listOfNotNull(context, question.detail, question.text).filter { it.isNotBlank() }.joinToString("\n\n")
    internal val form: JComponent = FormBuilder.createFormBuilder()
        .also { if (message.isNotEmpty()) it.addComponent(JBLabel(Submissions.literal(message))) }
        .addLabeledComponent(JBLabel("Login:").apply { labelFor = login }, login)
        .addLabeledComponent(JBLabel("Password:").apply { labelFor = password }, password)
        .panel

    init {
        title = Submissions.loginTitle(judge)
        setOKButtonText("Log In")
        init()
    }

    override fun createCenterPanel(): JComponent = form

    override fun getPreferredFocusedComponent(): JComponent = login

    public override fun doValidate(): ValidationInfo? {
        if (login.text.isBlank()) {
            return ValidationInfo("Enter your login", login)
        }
        val entered = password.password
        return try {
            if (entered.all(Char::isWhitespace)) ValidationInfo("Enter your password", password) else null
        } finally {
            entered.fill('\u0000')
        }
    }

    fun ask(): LoginCredentials? = try {
        show()
        if (isOK) LoginCredentials(login.text, password.password) else null
    } finally {
        password.text = ""
    }
}
