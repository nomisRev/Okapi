package dokka.mkdocs

import org.jetbrains.amper.plugins.Classpath
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.ModuleSources
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.pathString

/**
 * Documents one module with Dokka and the renderer of Dokka for MkDocs, into [outputDir]. Its templates are left for the publication
 * of all the modules, as `dokkaGenerateModuleMkdocs` leaves them in Gradle.
 *
 * A `jvm` module is one source set, analysed for the JVM. A `kmp` module is its common code, `src`, analysed as common code against
 * the metadata of its libraries, which is how Gradle's Dokka sees a `commonMain`; a page tags its declarations with `common`.
 * Its code for one platform (`src@jvm`) is not documented yet. The modules of this project that a module depends on are not on
 * the classpath that the Toolchain gives a plugin, and have no metadata that it builds: their code is a source set of its own
 * here, analysed and not documented.
 *
 * It always runs: the code of those modules is not among its inputs.
 */
@OptIn(ExperimentalPathApi::class)
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun documentModule(
    moduleName: String,
    compilerArguments: List<String>?,
    settings: DokkaSettings,
    @Input moduleFile: Path,
    @Input classpath: Classpath,
    @Input sources: ModuleSources,
    @Input dokka: Classpath,
    @Input analysisPatch: Classpath,
    @Input plugins: Classpath,
    @Output outputDir: Path,
) {
    val work = outputDir.resolveSibling("$moduleName.work")
    outputDir.deleteRecursively()
    (work / "dokka-configuration.json").deleteIfExists()
    work.createDirectories()
    val jvmClasspath = classpath.resolvedFiles
    val module = ModuleFile(moduleFile.parent)
    val links = externalLinks(jvmClasspath, settings.links)
    fun id(name: String) = SourceSetId(moduleName, name)
    val platform: String
    val sourceRoots: List<Path>
    val analysisClasspath: List<Path>
    if (module.isMultiplatform) {
        val platformSources = module.platforms.map { module.directory / "src@$it" }.filter { it.exists() }
        check(platformSources.isEmpty() || settings.commonOnly) {
            "Dokka cannot document ${platformSources.map { it.name }} yet. Set commonOnly to publish just src."
        }
        platform = "common"
        sourceRoots = [module.directory / "src"]
        analysisClasspath = commonKlibs(jvmClasspath, work)
    } else {
        platform = "jvm"
        sourceRoots = sources.sourceDirectories.filter { it.exists() }
        analysisClasspath = jvmClasspath
    }
    // The classpath of the Toolchain has no jar of the modules of this project: their code is analysed with the module's.
    val dependencies = module.allLocalDependencies().map { it / "src" }.filter { it.exists() }
    val sourceSets = buildList {
        if (dependencies.isNotEmpty()) {
            add(
                SourceSet(
                    sourceSetID = id("dependencies"),
                    displayName = "dependencies",
                    analysisPlatform = platform,
                    classpath = analysisClasspath.map { it.pathString },
                    sourceRoots = dependencies.map { it.pathString },
                    // Their pages are those of their own module.
                    perPackageOptions = [PackageOptions(matchingRegex = ".*", suppress = true)],
                ),
            )
        }
        add(
            SourceSet(
                sourceSetID = id(platform),
                displayName = platform,
                analysisPlatform = platform,
                classpath = analysisClasspath.map { it.pathString },
                sourceRoots = sourceRoots.map { it.pathString },
                dependentSourceSets = if (dependencies.isEmpty()) [] else [id("dependencies")],
                externalDocumentationLinks = links,
                suppressedFiles = settings.suppressedFiles.map { (module.directory / it).pathString },
            ),
        )
    }
    val configuration = DokkaConfiguration(
        moduleName = moduleName,
        outputDir = outputDir.pathString,
        // The class of the patch comes first, so that it is loaded in the place of Dokka's.
        pluginsClasspath = (analysisPatch.resolvedFiles + plugins.resolvedFiles).map { it.pathString }.distinct(),
        sourceSets = sourceSets,
        delayTemplateSubstitution = true,
    )
    runDokka(
        dokka.resolvedFiles.single { it.fileName.toString().startsWith("dokka-cli") },
        configuration,
        work / "dokka-configuration.json",
        ["dokka.languageFeatures" to languageFeatures(compilerArguments.orEmpty()).joinToString(",")].toMap(),
    )
}

/** The language features that [arguments] turn on, named as `LanguageFeature` names them: `-XXLanguage:+CollectionLiterals` is `CollectionLiterals`. */
internal fun languageFeatures(arguments: List<String>): List<String> = buildList {
    for (argument in arguments) {
        when {
            argument.startsWith("-XXLanguage:+") -> add(argument.removePrefix("-XXLanguage:+"))
            // `[a, b] = x` by position, and `(a, b) = x` by name: the features that kotlinc 2.5.0 turns on for this flag.
            argument == "-Xname-based-destructuring=complete" ->
                addAll(["NameBasedDestructuring", "DeprecateNameMismatchInShortDestructuringWithParentheses", "EnableNameBasedDestructuringShortForm"])
        }
    }
}
