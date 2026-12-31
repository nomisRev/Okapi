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
    // Online, to read the `package-list` of the libraries it links to.
    val offlineMode: Boolean = false,
    val failOnWarning: Boolean = false,
)

@Serializable
internal data class SourceSet(
    val sourceSetID: SourceSetId,
    val displayName: String,
    val classpath: List<String>,
    val sourceRoots: List<String>,
    val analysisPlatform: String,
    val dependentSourceSets: List<SourceSetId> = [],
    val externalDocumentationLinks: List<ExternalLink> = [],
    val suppressedFiles: List<String> = [],
    val perPackageOptions: List<PackageOptions> = [],
    val jdkVersion: Int = 21,
    val skipEmptyPackages: Boolean = true,
)

/** The documentation of a library, whose `package-list` says which packages are documented there. */
@Serializable
internal data class ExternalLink(val url: String, val packageListUrl: String)

@Serializable
internal data class PackageOptions(
    val matchingRegex: String,
    val suppress: Boolean,
    val documentedVisibilities: List<String> = ["PUBLIC"],
    val reportUndocumented: Boolean = false,
    val skipDeprecated: Boolean = false,
    val includeNonPublic: Boolean = false,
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
