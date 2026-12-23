package dokka.mkdocs.site

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.amper.plugins.Classpath
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path
import kotlin.concurrent.thread
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.div
import kotlin.io.path.isDirectory
import kotlin.io.path.pathString
import kotlin.io.path.writeText

/**
 * Puts the [modules] that `dokka-mkdocs` documented in [documented] together into one site, in [outputDir]: the page of all modules,
 * and the links between them. It is `dokkaGeneratePublicationMkdocs` of Gradle.
 */
@OptIn(ExperimentalPathApi::class)
@TaskAction
fun publishModules(
    modules: List<String>,
    @Input documented: Path,
    @Input dokka: Classpath,
    @Input plugins: Classpath,
    @Output outputDir: Path,
) {
    val missing = modules.filter { !(documented / it).isDirectory() }
    check(missing.isEmpty()) { "Not documented: $missing. Enable `dokka-mkdocs` in their module.yaml, and run `./kotlin do dokka`." }
    val work = outputDir.resolveSibling("site.work")
    outputDir.deleteRecursively()
    work.deleteRecursively()
    work.createDirectories()
    val configuration = Publication(
        moduleName = "API",
        outputDir = outputDir.pathString,
        // The aggregator of Dokka for MkDocs depends on dokka-core, which Dokka refuses among its plugins: it has it itself.
        pluginsClasspath = plugins.resolvedFiles.filterNot { it.fileName.toString().startsWith("dokka-core-") }.map { it.pathString }.distinct(),
        modules = modules.map { Module(it, (documented / it).pathString, it) },
    )
    val file = work / "dokka-configuration.json"
    // Dokka reads a field that is left out as null, also where it has a default.
    file.writeText(Json { encodeDefaults = true }.encodeToString(configuration))
    val cli = dokka.resolvedFiles.single { it.fileName.toString().startsWith("dokka-cli") }
    val java = ProcessHandle.current().info().command().orElse("java")
    val process = ProcessBuilder(java, "-jar", cli.pathString, file.pathString).start()
    val capture = [thread { process.inputStream.copyTo(System.out) }, thread { process.errorStream.copyTo(System.err) }]
    val exit = process.waitFor()
    capture.forEach { it.join() }
    check(exit == 0) { "Dokka ended with $exit. Its log is above." }
}

/** The JSON configuration of Dokka's CLI for a site of several modules: https://kotlinlang.org/docs/dokka-cli.html#json-configuration */
@Serializable
internal data class Publication(
    val moduleName: String,
    val outputDir: String,
    val pluginsClasspath: List<String>,
    val modules: List<Module>,
    val sourceSets: List<String> = [],
    val offlineMode: Boolean = true,
)

@Serializable
internal data class Module(
    val name: String,
    val sourceOutputDirectory: String,
    val relativePathToOutputDirectory: String,
    val includes: List<String> = [],
)
