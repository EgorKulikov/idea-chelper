package net.egork.chelper.codegeneration

import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiRecursiveElementWalkingVisitor
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import net.egork.chelper.task.StreamConfiguration
import net.egork.chelper.task.Task
import net.egork.chelper.task.TestType
import net.egork.chelper.util.FileUtilities
import net.egork.chelper.util.Messenger
import net.egork.chelper.util.Utilities
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFileAnnotationList
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtImportList
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.lexer.KtTokens
import java.io.IOException
import java.util.TreeSet

/**
 * Builds a single Kotlin file out of a task and the project code it uses.
 *
 * The task file is copied whole. From the rest of the project only what is reachable from it is taken:
 * top-level functions, properties and classes are the units, and inside a class the member functions that
 * nobody refers to are dropped (unless they override something or are operators, which can be called
 * without a visible reference). References are found by resolving the code, so anything the IDE can
 * navigate to is followed.
 */
class KotlinSolutionGenerator private constructor(
    private val project: Project,
    private val task: Task,
    private val taskFile: KtFile,
) {
    private val fileIndex = ProjectFileIndex.getInstance(project)
    private val excludedPackages = Utilities.getData(project)?.excludedPackages.orEmpty().filter { it.isNotBlank() }

    /** Top-level declarations outside the task file that go into the result. */
    private val units = LinkedHashSet<KtDeclaration>()

    /** Member functions of [units] that are referred to. */
    private val usedMembers = HashSet<KtDeclaration>()
    private val queue = ArrayDeque<PsiElement>()
    private val files = LinkedHashSet<KtFile>()
    private val problems = LinkedHashSet<String>()
    private val overridden = HashMap<KtNamedFunction, List<PsiElement?>>()

    /**
     * A task class with a run method reads its test cases itself; the test type of the task is only
     * for classes without one.
     */
    private val hasRun: Boolean = taskFile.declarations.filterIsInstance<KtClassOrObject>()
        .filter { it.name == simpleName(task.taskClass) }
        .any { aClass -> aClass.declarations.any { it is KtNamedFunction && it.name == "run" && it.valueParameters.size == 2 } }

    /** A run method that takes the streams makes the input and the output of the task itself. */
    private val ownStreams: Boolean = taskFile.declarations.filterIsInstance<KtClassOrObject>()
        .filter { it.name == simpleName(task.taskClass) }
        .any { aClass ->
            aClass.declarations.any {
                it is KtNamedFunction && it.name == "run" &&
                    it.valueParameters.map { parameter -> parameter.typeReference?.text?.substringAfterLast('.') } ==
                    listOf("InputStream", "OutputStream")
            }
        }

    private fun generate(): Result {
        for (declaration in taskFile.declarations) {
            scan(declaration)
        }
        // The task file is copied whole, so what its overrides override has to be declared even when
        // nothing calls it.
        for (function in PsiTreeUtil.collectElementsOfType(taskFile, KtNamedFunction::class.java)) {
            if (function.hasModifier(KtTokens.OVERRIDE_KEYWORD)) {
                for (overridden in overriddenDeclarations(function)) {
                    if (overridden != null) {
                        addTarget(overridden)
                    }
                }
            }
        }
        val inputInlined = !ownStreams && addClass(task.inputClass,
            if (!hasRun && task.testType == TestType.MULTI_NUMBER) setOf("next") else emptySet())
        val outputInlined = !ownStreams && addClass(task.outputClass, setOf("close"))
        do {
            while (queue.isNotEmpty()) {
                scan(queue.removeFirst())
            }
            keepNeededOverrides()
        } while (queue.isNotEmpty())

        val imports = TreeSet<String>()
        val fileAnnotations = LinkedHashSet<String>()
        for (file in listOf(taskFile) + files) {
            for (directive in file.importDirectives) {
                keptImport(directive)?.let { imports.add(it) }
            }
            file.fileAnnotationList?.let { fileAnnotations.add(it.text.trim()) }
        }
        checkNameClashes()

        val source = StringBuilder()
        for (annotation in fileAnnotations) {
            source.append(annotation).append('\n')
        }
        if (fileAnnotations.isNotEmpty()) {
            source.append('\n')
        }
        for (import in imports) {
            source.append(import).append('\n')
        }
        if (imports.isNotEmpty()) {
            source.append('\n')
        }
        source.append("/**\n * Built using CHelper plug-in\n * Actual solution is at the top\n")
        val author = Utilities.getData(project)?.author.orEmpty()
        if (author.isNotEmpty()) {
            source.append(" * @author ").append(author).append('\n')
        }
        source.append(" */\n")
        source.append(taskFileBody().trim()).append("\n\n")
        source.append(mainFunction(inputInlined, outputInlined)).append('\n')
        val ordered = units.sortedWith(compareBy({ it.containingKtFile.virtualFile?.path.orEmpty() }, { it.textOffset }))
        for (unit in ordered) {
            source.append('\n').append(render(unit)).append('\n')
        }
        return Result(source.toString(), problems.toList())
    }

    private fun taskFileBody(): String {
        val body = StringBuilder()
        var child = taskFile.firstChild
        while (child != null) {
            if (child !is KtPackageDirective && child !is KtImportList && child !is KtFileAnnotationList) {
                body.append(child.text)
            }
            child = child.nextSibling
        }
        return body.toString()
    }

    /**
     * Adds a class the generated main function uses, together with the members it calls.
     *
     * @return true if the class is part of the project and gets inlined, false if it stays an import
     */
    private fun addClass(fqn: String, calledFromMain: Set<String>): Boolean {
        val aClass = JavaPsiFacade.getInstance(project).findClass(fqn, GlobalSearchScope.allScope(project))
        if (aClass == null) {
            problems.add("Class $fqn is not found, the generated file will likely not compile")
            return false
        }
        addTarget(aClass)
        val origin = (aClass as? KtLightElement<*, *>)?.kotlinOrigin as? KtClassOrObject ?: return false
        if (origin !in units) {
            return false
        }
        for (declaration in origin.declarations) {
            if (declaration is KtNamedFunction && declaration.name in calledFromMain) {
                addTarget(declaration)
            }
        }
        // the member may also be inherited from another class of the project
        for (name in calledFromMain) {
            for (method in aClass.findMethodsByName(name, true)) {
                addTarget(method)
            }
        }
        return true
    }

    private fun scan(root: PsiElement) {
        root.accept(object : PsiRecursiveElementWalkingVisitor() {
            override fun visitElement(element: PsiElement) {
                if (element is KDoc) {
                    return
                }
                if (element !== root && isPrunable(element) && element !in usedMembers) {
                    // looked at only when something refers to it
                    return
                }
                if (element is KtElement) {
                    for (reference in element.references) {
                        for (target in resolve(reference)) {
                            addTarget(target)
                        }
                    }
                }
                super.visitElement(element)
            }
        })
    }

    private fun resolve(reference: PsiReference): List<PsiElement> {
        return try {
            if (reference is PsiPolyVariantReference) {
                reference.multiResolve(false).mapNotNull { it.element }
            } else {
                listOfNotNull(reference.resolve())
            }
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: IndexNotReadyException) {
            throw e
        } catch (e: Exception) {
            if (problems.add("Could not resolve some references (${e.javaClass.simpleName}: ${e.message}); the generated file may be incomplete")) {
                LOG.warn(e)
            }
            emptyList()
        }
    }

    private fun addTarget(target: PsiElement) {
        val element = (target as? KtLightElement<*, *>)?.kotlinOrigin ?: target
        val file = element.containingFile ?: return
        val virtualFile = file.virtualFile ?: return
        if (!fileIndex.isInSourceContent(virtualFile)) {
            return
        }
        if (file !is KtFile) {
            if (file.name.endsWith(".java")) {
                problems.add("${file.name} is Java code and cannot be inlined into a Kotlin solution")
            }
            return
        }
        if (file == taskFile) {
            return
        }
        val packageName = file.packageFqName.asString()
        if (excludedPackages.any { packageName.startsWith(it) || "$packageName.".startsWith(it) }) {
            return
        }
        val unit = topLevelDeclaration(element) ?: return
        if (units.add(unit)) {
            files.add(file)
            queue.add(unit)
        }
        // a member that was skipped when its class was scanned becomes needed now
        var current: PsiElement? = element
        while (current != null && current !== unit) {
            if (isPrunable(current)) {
                markUsed(current as KtNamedFunction)
            }
            current = current.parent
        }
    }

    private fun markUsed(function: KtNamedFunction) {
        if (!usedMembers.add(function)) {
            return
        }
        queue.add(function)
        if (function.hasModifier(KtTokens.OVERRIDE_KEYWORD)) {
            // what it overrides has to be declared, or the override does not compile
            for (overridden in overriddenDeclarations(function)) {
                if (overridden != null) {
                    addTarget(overridden)
                }
            }
        }
    }

    /**
     * An override that nobody calls directly is still needed when the function it overrides is kept
     * (it may be called through the supertype) or comes from outside the inlined code (toString,
     * compareTo, run and the like).
     */
    private fun keepNeededOverrides() {
        for (unit in units.toList()) {
            for (function in PsiTreeUtil.collectElementsOfType(unit, KtNamedFunction::class.java)) {
                if (function in usedMembers || !isPrunable(function) || !function.hasModifier(KtTokens.OVERRIDE_KEYWORD)) {
                    continue
                }
                if (isInsideDropped(function, unit)) {
                    // e.g. a method of an anonymous object created in a function that is itself not needed
                    continue
                }
                val overridden = overriddenDeclarations(function)
                if (overridden.isEmpty() || overridden.any { it == null || isKept(it) }) {
                    markUsed(function)
                }
            }
        }
    }

    private fun isInsideDropped(element: PsiElement, unit: PsiElement): Boolean {
        var current = element.parent
        while (current != null && current !== unit) {
            if (isPrunable(current) && current !in usedMembers) {
                return true
            }
            current = current.parent
        }
        return false
    }

    private fun isKept(declaration: PsiElement): Boolean {
        val virtualFile = declaration.containingFile?.virtualFile ?: return true
        if (declaration.containingFile !is KtFile || !fileIndex.isInSourceContent(virtualFile)) {
            return true
        }
        return !isPrunable(declaration) || declaration in usedMembers
    }

    /**
     * @return declarations of everything the function overrides, directly or not; null stands for a
     * declaration without source, such as one from the standard library
     */
    private fun overriddenDeclarations(function: KtNamedFunction): List<PsiElement?> {
        return overridden.getOrPut(function) {
            try {
                analyze(function) {
                    function.symbol.allOverriddenSymbols.map { it.psi }.toList()
                }
            } catch (e: ProcessCanceledException) {
                throw e
            } catch (e: IndexNotReadyException) {
                throw e
            } catch (e: Exception) {
                LOG.warn(e)
                emptyList()
            }
        }
    }

    private fun topLevelDeclaration(element: PsiElement): KtDeclaration? {
        var current: PsiElement? = element
        while (current != null && current !is PsiFile) {
            val parent = current.parent
            if (parent is KtFile && current is KtDeclaration) {
                return current
            }
            current = parent
        }
        return null
    }

    /**
     * Member functions can be left out when nothing needs them, see [markUsed] and [keepNeededOverrides]
     * for what "needs" means. Operators always stay, they are few and are called through syntax; so does
     * the abstract function of a fun interface, without which lambdas could not be converted to it.
     */
    private fun isPrunable(element: PsiElement): Boolean {
        if (element !is KtNamedFunction) {
            return false
        }
        if (element.containingFile == taskFile) {
            // the task file is copied as it is
            return false
        }
        val body = element.parent as? KtClassBody ?: return false
        val owner = body.parent as? KtClassOrObject ?: return false
        if (element.hasModifier(KtTokens.OPERATOR_KEYWORD) || element.annotationEntries.isNotEmpty()) {
            return false
        }
        if (owner is KtClass && owner.isInterface() && owner.hasModifier(KtTokens.FUN_KEYWORD) && !element.hasBody()) {
            return false
        }
        return true
    }

    /** Text of the declaration without the members that were pruned. */
    private fun render(unit: KtDeclaration): String {
        val cuts = ArrayList<IntRange>()
        unit.accept(object : PsiRecursiveElementWalkingVisitor() {
            override fun visitElement(element: PsiElement) {
                if (element !== unit && isPrunable(element) && element !in usedMembers) {
                    var start = element.textRange.startOffset
                    val previous = element.prevSibling
                    if (previous is PsiWhiteSpace) {
                        start = previous.textRange.startOffset
                    }
                    cuts.add(start until element.textRange.endOffset)
                    return
                }
                super.visitElement(element)
            }
        })
        val base = unit.textRange.startOffset
        val text = unit.text
        if (cuts.isEmpty()) {
            return text
        }
        val result = StringBuilder()
        var position = 0
        for (cut in cuts.sortedBy { it.first }) {
            result.append(text, position, cut.first - base)
            position = cut.last + 1 - base
        }
        result.append(text, position, text.length)
        return result.toString()
    }

    /**
     * What an import becomes in the generated file, null if it goes away. Imports from outside the
     * inlined code stay. Everything inlined ends up in the default package, so an import of a top level
     * declaration is no longer needed, while an import of something nested (an enum entry, a member of
     * an object, a nested class) is still needed, now without the package.
     */
    private fun keptImport(directive: KtImportDirective): String? {
        val fqName = directive.importedFqName ?: return directive.text.trim()
        val packageName = projectPackage(directive) ?: return directive.text.trim()
        val alias = directive.aliasName
        val full = fqName.asString()
        val rest = if (packageName.isEmpty()) full else full.removePrefix(packageName).removePrefix(".")
        // Something nested can only be imported if what it is nested in made it into the file; an import
        // nothing uses does not bring its target along.
        val outer = rest.substringBefore('.')
        val inlined = rest.isEmpty() || (taskFile.declarations + units).any { it.name == outer }
        if (directive.isAllUnder) {
            return if (rest.isEmpty() || !inlined) null else "import $rest.*"
        }
        if (!rest.contains('.')) {
            if (alias != null) {
                problems.add("'${directive.text.trim()}' renames a declaration that is inlined; import aliases " +
                    "cannot be kept, use the real name")
            }
            return null
        }
        if (!inlined) {
            return null
        }
        return if (alias == null) "import $rest" else "import $rest as $alias"
    }

    /**
     * @return the package of the project the import takes something from, or null when it is an import
     * from outside the inlined code (a library, or an excluded package of the project)
     */
    private fun projectPackage(directive: KtImportDirective): String? {
        val fqName = directive.importedFqName ?: return null
        var name = if (directive.isAllUnder) fqName else fqName.parent()
        val facade = JavaPsiFacade.getInstance(project)
        val scope = GlobalSearchScope.projectScope(project)
        while (!name.isRoot) {
            // The innermost package the name goes through decides: a library package that merely shares
            // its first parts with the project (net.egork.other next to net.egork.lib) is not the project's.
            val aPackage = facade.findPackage(name.asString())
            if (aPackage != null) {
                if (aPackage.getDirectories(scope).isEmpty()) {
                    return null
                }
                val packageName = name.asString()
                // code of an excluded package is not inlined, so its imports have to stay
                val excluded = excludedPackages.any { packageName.startsWith(it) || "$packageName.".startsWith(it) }
                return if (excluded) null else packageName
            }
            name = name.parent()
        }
        return null
    }

    private fun checkNameClashes() {
        val seen = HashMap<String, KtDeclaration>()
        for (declaration in taskFile.declarations + units) {
            val name = declaration.name ?: continue
            val key = when (declaration) {
                is KtNamedFunction -> {
                    val receiver = declaration.receiverTypeReference?.text.orEmpty()
                    val parameters = declaration.valueParameters.joinToString(",") { it.typeReference?.text.orEmpty() }
                    "fun $receiver.$name($parameters)"
                }

                is KtProperty -> "val ${declaration.receiverTypeReference?.text.orEmpty()}.$name"
                else -> "type $name"
            }
            val other = seen.put(key, declaration)
            if (other != null) {
                problems.add(
                    "'$name' is declared both in ${other.containingKtFile.name} and in ${declaration.containingKtFile.name}; " +
                            "in a single file they clash"
                )
            }
        }
    }

    private fun mainFunction(inputInlined: Boolean, outputInlined: Boolean): String {
        val builder = StringBuilder()
        builder.append("fun main() {\n")
        if (task.includeLocale) {
            builder.append("    java.util.Locale.setDefault(java.util.Locale.US)\n")
        }
        when (task.input.type) {
            StreamConfiguration.StreamType.STANDARD -> builder.append("    val inputStream: java.io.InputStream = System.`in`\n")
            StreamConfiguration.StreamType.LOCAL_REGEXP -> {
                builder.append("    val inputStream: java.io.InputStream = java.io.FileInputStream(\n")
                builder.append("        java.io.File(\".\").listFiles { _, name -> name.matches(Regex(")
                    .append(literal(task.input.fileName)).append(")) }!!\n")
                builder.append("            .maxByOrNull { it.lastModified() }!!\n")
                builder.append("    )\n")
            }

            else -> builder.append("    val inputStream: java.io.InputStream = java.io.FileInputStream(")
                .append(literal(task.input.getFileName(task.name, ".in"))).append(")\n")
        }
        if (task.output.type == StreamConfiguration.StreamType.STANDARD) {
            builder.append("    val outputStream: java.io.OutputStream = System.out\n")
        } else {
            builder.append("    val outputStream: java.io.OutputStream = java.io.FileOutputStream(")
                .append(literal(task.output.getFileName(task.name, ".out"))).append(")\n")
        }
        if (ownStreams) {
            builder.append("    ").append(simpleName(task.taskClass)).append("().run(inputStream, outputStream)\n")
            builder.append("}\n")
            return builder.toString()
        }
        val inputClass = if (inputInlined) simpleName(task.inputClass) else task.inputClass
        val outputClass = if (outputInlined) simpleName(task.outputClass) else task.outputClass
        builder.append("    val inp = ").append(inputClass).append("(inputStream)\n")
        builder.append("    val out = ").append(outputClass).append("(outputStream)\n")
        builder.append("    val solver = ").append(simpleName(task.taskClass)).append("()\n")
        when (if (hasRun) null else task.testType) {
            null -> builder.append("    solver.run(inp, out)\n")

            TestType.MULTI_NUMBER -> {
                builder.append("    val testCount = inp.next().toInt()\n")
                builder.append("    for (i in 1..testCount) {\n")
                builder.append("        solver.solve(i, inp, out)\n")
                builder.append("    }\n")
            }

            TestType.MULTI_EOF -> {
                builder.append("    try {\n")
                builder.append("        var testNumber = 1\n")
                builder.append("        while (true) {\n")
                builder.append("            solver.solve(testNumber++, inp, out)\n")
                builder.append("        }\n")
                builder.append("    } catch (e: UnknownError) {\n")
                builder.append("    } catch (e: java.util.NoSuchElementException) {\n")
                builder.append("    }\n")
            }

            else -> builder.append("    solver.solve(1, inp, out)\n")
        }
        builder.append("    out.close()\n")
        builder.append("}\n")
        return builder.toString()
    }

    private fun simpleName(fqn: String) = fqn.substringAfterLast('.')

    /** A Kotlin string literal with the given value: file names and patterns come from outside. */
    private fun literal(value: String): String {
        val result = StringBuilder("\"")
        for (c in value) {
            when (c) {
                '\\' -> result.append("\\\\")
                '"' -> result.append("\\\"")
                '$' -> result.append("\\$")
                '\n' -> result.append("\\n")
                '\r' -> result.append("\\r")
                '\t' -> result.append("\\t")
                else -> if (c < ' ') result.append(String.format("\\u%04x", c.code)) else result.append(c)
            }
        }
        return result.append('"').toString()
    }

    private class Result(val source: String, val problems: List<String>)

    companion object {
        private val LOG = com.intellij.openapi.diagnostic.Logger.getInstance(KotlinSolutionGenerator::class.java)

        /**
         * Generates the submission for a Kotlin task and writes it to the output directory.
         */
        @JvmStatic
        fun createSourceFile(task: Task, project: Project, taskVirtualFile: VirtualFile): Boolean {
            if (DumbService.isDumb(project)) {
                Messenger.publishMessage("Indexing is in progress, the submission file was not built", NotificationType.WARNING)
                return false
            }
            val computation = ThrowableComputable<Result?, RuntimeException> {
                ReadAction.compute<Result?, RuntimeException> {
                    val file = PsiManager.getInstance(project).findFile(taskVirtualFile) as? KtFile
                    if (file == null) null else KotlinSolutionGenerator(project, task, file).generate()
                }
            }
            // resolving Kotlin code is not allowed on the UI thread
            val result = if (ApplicationManager.getApplication().isDispatchThread) {
                ProgressManager.getInstance()
                    .runProcessWithProgressSynchronously(computation, "Inlining Library Code", true, project)
            } else {
                computation.compute()
            }
            if (result == null) {
                Messenger.publishMessage("${taskVirtualFile.name} could not be read as Kotlin, the submission file was " +
                    "not built", NotificationType.ERROR)
                return false
            }
            for (problem in result.problems) {
                Messenger.publishMessage(problem, NotificationType.WARNING)
            }
            val directory = FileUtilities.createDirectoryIfMissing(project, Utilities.getData(project).outputDirectory)
                ?: return false
            return FileUtilities.writeTextFile(directory, task.mainClass + ".kt", result.source) != null
        }

        /**
         * Same as [createSourceFile] but only returns the text; used by tests.
         */
        @JvmStatic
        fun generateSource(task: Task, project: Project, file: KtFile, problems: MutableList<String>): String {
            val result = KotlinSolutionGenerator(project, task, file).generate()
            problems.addAll(result.problems)
            return result.source
        }
    }
}
