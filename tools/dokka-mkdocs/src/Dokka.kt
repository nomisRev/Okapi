package dokka.mkdocs

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Path
import kotlin.concurrent.thread
import kotlin.io.path.pathString
import kotlin.io.path.writeText

/** The JSON configuration of Dokka's CLI: https://kotlinlang.org/docs/dokka-cli.html#json-configuration */
@Serializable
internal data class DokkaConfiguration(
    val moduleName: String,
    val outputDir: String,
    val pluginsClasspath: List<String>,
    val sourceSets: List<SourceSet> = [],
    val modules: List<Module> = [],
    val delayTemplateSubstitution: Boolean = false,
    val offlineMode: Boolean = true,
    val failOnWarning: Boolean = false,
)

@Serializable
internal data class SourceSet(
    val sourceSetID: SourceSetId,
    val displayName: String,
    val classpath: List<String>,
    val sourceRoots: List<String>,
    val analysisPlatform: String = "jvm",
    val jdkVersion: Int = 21,
    val skipEmptyPackages: Boolean = true,
)

@Serializable
internal data class SourceSetId(val scopeId: String, val sourceSetName: String)

/** A module that was documented on its own, with `delayTemplateSubstitution`, for a publication of several. */
@Serializable
internal data class Module(
    val name: String,
    val sourceOutputDirectory: String,
    val relativePathToOutputDirectory: String,
    val includes: List<String> = [],
)

/** Runs Dokka's CLI on [configuration] in a JVM of its own, with [systemProperties]; its output goes to this task's. */
internal fun runDokka(cli: Path, configuration: DokkaConfiguration, file: Path, systemProperties: Map<String, String> = emptyMap()) {
    // Dokka reads a field that is left out as null, also where it has a default.
    file.writeText(Json { encodeDefaults = true }.encodeToString(configuration))
    val java = ProcessHandle.current().info().command().orElse("java")
    val command = buildList {
        add(java)
        for ([key, value] in systemProperties) add("-D$key=$value")
        addAll(["-jar", cli.pathString, file.pathString])
    }
    val process = ProcessBuilder(command).start()
    val capture = [thread { process.inputStream.copyTo(System.out) }, thread { process.errorStream.copyTo(System.err) }]
    val exit = process.waitFor()
    capture.forEach { it.join() }
    check(exit == 0) { "Dokka ended with $exit. Its log is above." }
}
