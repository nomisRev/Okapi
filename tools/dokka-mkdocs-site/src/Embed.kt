package dokka.mkdocs.site

import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.io.File
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.copyToRecursively
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.div
import kotlin.io.path.readLines
import kotlin.io.path.writeText

// Ported from the Gradle plugin of Dokka for MkDocs, opensavvy/automation/dokka-material-mkdocs, dokka-mkdocs/src/main/kotlin/DokkaMkDocsPlugin.kt
// (Apache 2.0, OpenSavvy): the tasks dokkaCopyIntoMkDocs, generateMkDocsNavigation, embedMkDocsNavigation and removeMkDocsNavigation.

private const val START = "# !!! EMBEDDED DOKKA START, DO NOT COMMIT !!! #"
private const val END = "# !!! EMBEDDED DOKKA END, DO NOT COMMIT !!! #"

/**
 * Copies the pages of [site] into [api], a folder of the documentation that git ignores, and lists them in the navigation of [mkdocs],
 * between its markers. What was between them before is replaced.
 */
@OptIn(ExperimentalPathApi::class)
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun embedIntoMkDocs(@Input site: Path, @Output api: Path, @Output mkdocs: Path) {
    api.deleteRecursively()
    api.createDirectories()
    site.copyToRecursively(api, followLinks = false, overwrite = true)
    (api / ".gitignore").writeText("*\n")
    replaceNavigation(mkdocs, navigation(api.toFile()))
}

/** Takes the pages out of the documentation and out of the navigation of [mkdocs]: what `clean` does in Gradle. */
// Its paths are declared as inputs: `embed` is the one task that produces them, and this one only runs when it is asked for.
@OptIn(ExperimentalPathApi::class)
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun removeFromMkDocs(@Input(inferTaskDependency = false) api: Path, @Input(inferTaskDependency = false) mkdocs: Path) {
    api.deleteRecursively()
    replaceNavigation(mkdocs, [])
}

private fun replaceNavigation(mkdocs: Path, entries: List<String>) {
    val lines = mkdocs.readLines()
    check(START in lines && END in lines) { "$mkdocs has no markers for the pages of Dokka. Add these two lines at the end of its nav:\n$START\n$END" }
    val before = lines.takeWhile { it != START }
    val after = lines.takeLastWhile { it != END }
    mkdocs.writeText((before + START + entries + END + after).joinToString("\n", postfix = "\n"))
}

/** The entries of the navigation for the pages in [root]: a section "Reference", a section for each module, then its packages. */
internal fun navigation(root: File): List<String> {
    val files = root.walkBottomUp()
        // A folder that holds only folders is not a page.
        .onEnter { folder -> folder.walkBottomUp().any { it.isFile } }
        .toList()

    // A package `a.b` is the parent of the package `a.b.c`, though both are folders of the module.
    val parents = mutableMapOf<File, File>()
    val folders = files.filter { it.isDirectory }.sortedBy { it.path.length }
    for (folder in folders) {
        if (folder == root) continue
        val parent = folder.parentFile
        val logical = folders.filter { it.parentFile == parent && folder.name.startsWith(it.name + ".") }.maxByOrNull { it.name.length }
        parents[folder] = logical ?: parent
    }
    for (file in files.filter { it.isFile }) parents[file] = file.parentFile

    val rootNode = Node(root, "")
    val nodes = mutableMapOf(root to rootNode)
    for (file in files.sortedBy { it.path.length }) {
        if (file == root) continue
        val parent = parents[file] ?: root
        val parentNode = nodes[parent] ?: rootNode
        val parentIsPackage = parentNode.name.startsWith("Package ")
        val parentIsModule = parent.isDirectory && parent.parentFile == root

        var display = file.name
        var isPackage = false
        if (file.isDirectory) {
            if (parentIsModule) {
                isPackage = true
            } else if (parentIsPackage && file.name.startsWith(parent.name + ".")) {
                display = file.name.removePrefix(parent.name + ".")
                isPackage = true
            }
        }
        val isModule = parent == root && file.isDirectory
        val pretty = if (isModule) display else display.decodeAsDokkaUrl(capitalize = !isPackage)
        val node = Node(file, if (isPackage) "Package $pretty" else pretty)
        nodes[file] = node
        parentNode.children.add(node)
    }
    rootNode.sort()
    return buildList { rootNode.render(root, this, 0) }
}

private class Node(val file: File, val name: String) {
    val children = mutableListOf<Node>()

    fun sort() {
        children.sortWith { a, b ->
            when {
                a.file.name == "index.md" -> -1
                b.file.name == "index.md" -> 1
                a.file.isDirectory && b.file.isDirectory && a.name.startsWith("Package ") != b.name.startsWith("Package ") ->
                    if (a.name.startsWith("Package ")) -1 else 1
                a.file.isDirectory != b.file.isDirectory -> if (a.file.isDirectory) -1 else 1
                else -> a.name.compareTo(b.name, ignoreCase = true)
            }
        }
        children.forEach { it.sort() }
    }

    fun render(root: File, lines: MutableList<String>, depth: Int) {
        val indent = "    ".repeat(depth) + "  "
        when {
            file == root -> {
                lines += "  - API:"
                children.forEach { it.render(root, lines, 1) }
            }
            file.isDirectory -> {
                lines += "$indent- \"${name.removePrefix("Package ")}\":"
                children.forEach { it.render(root, lines, depth + 1) }
            }
            file.isFile && file.name.endsWith(".md") -> lines += "$indent- api/${file.relativeTo(root).invariantSeparatorsPath}"
        }
    }
}

/** The name of a declaration from the name of its page: Dokka writes `Endpoint` as `-endpoint`, and `bearer` as `bearer`. */
internal fun String.decodeAsDokkaUrl(capitalize: Boolean = true): String {
    val decoded = if (contains('-') && !startsWith("-")) {
        split('-').joinToString(" ") { word -> if (capitalize) word.replaceFirstChar { it.titlecase() } else word }
    } else {
        var result = this
        var index: Int
        while (result.indexOf('-').also { index = it } >= 0) {
            val next = result.getOrNull(index + 1)
            val replaced = (if (capitalize) next?.uppercase() else next?.toString()) ?: ""
            result = result.substring(0 until index) + replaced + result.substring((index + 2).coerceAtMost(result.length))
        }
        result
    }
    return if (capitalize) decoded.replaceFirstChar { it.uppercaseChar() } else decoded
}
