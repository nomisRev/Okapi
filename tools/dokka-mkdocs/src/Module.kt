package dokka.mkdocs

import org.jetbrains.amper.plugins.Classpath
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.ModuleSources
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.pathString

/**
 * Documents one module with Dokka and the renderer of Dokka for MkDocs, into [outputDir]. Its templates are left for the publication
 * of all the modules, as `dokkaGenerateModuleMkdocs` leaves them in Gradle.
 */
@OptIn(ExperimentalPathApi::class)
@TaskAction
fun documentModule(
    moduleName: String,
    compilerArguments: List<String>?,
    @Input classpath: Classpath,
    @Input sources: ModuleSources,
    @Input dokka: Classpath,
    @Input analysisPatch: Classpath,
    @Input plugins: Classpath,
    @Output outputDir: Path,
) {
    val work = outputDir.resolveSibling("$moduleName.work")
    outputDir.deleteRecursively()
    work.deleteRecursively()
    work.createDirectories()
    val configuration = DokkaConfiguration(
        moduleName = moduleName,
        outputDir = outputDir.pathString,
        // The class of the patch comes first, so that it is loaded in the place of Dokka's.
        pluginsClasspath = (analysisPatch.resolvedFiles + plugins.resolvedFiles).map { it.pathString }.distinct(),
        sourceSets = [
            SourceSet(
                sourceSetID = SourceSetId(moduleName, "main"),
                displayName = "jvm",
                classpath = classpath.resolvedFiles.map { it.pathString },
                sourceRoots = sources.sourceDirectories.filter { it.exists() }.map { it.pathString },
            ),
        ],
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
