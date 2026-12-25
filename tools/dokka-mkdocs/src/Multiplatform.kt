package dokka.mkdocs

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.yaml.snakeyaml.Yaml
import java.net.URI
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeBytes

/** What a module.yaml says that Dokka needs: the platforms of a `kmp` module, and the modules of this project it depends on. */
internal class ModuleFile(val directory: Path) {
    private val yaml: Map<String, Any?> = Yaml().load((directory / "module.yaml").readText()) ?: emptyMap()

    private val product: Any? get() = yaml["product"]

    val isMultiplatform: Boolean
        get() = when (val product = product) {
            is String -> product.startsWith("kmp/")
            is Map<*, *> -> (product["type"] as? String).orEmpty().startsWith("kmp/")
            else -> false
        }

    val platforms: List<String> get() = ((product as? Map<*, *>)?.get("platforms") as? List<*>).orEmpty().map { it.toString() }

    /** The modules of this project in `dependencies`, as their folders: `- ../http` and `- ../http: exported`. */
    val localDependencies: List<Path>
        get() = (yaml["dependencies"] as? List<*>).orEmpty().mapNotNull { entry ->
            val notation = when (entry) {
                is String -> entry
                is Map<*, *> -> entry.keys.singleOrNull() as? String
                else -> null
            }
            notation?.takeIf { it.startsWith(".") }?.let { directory.resolve(it).normalize() }
        }

    /** [localDependencies], and theirs. */
    fun allLocalDependencies(): List<Path> = buildList {
        val queue = ArrayDeque(localDependencies)
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (next in this) continue
            add(next)
            queue.addAll(ModuleFile(next).localDependencies)
        }
    }
}

/**
 * The klibs that the common code of a module is analysed against: the `commonMain` of each multiplatform library on [jvmClasspath].
 *
 * The JVM classpath of a `kmp` module has the `-jvm` part of each multiplatform library, whose Gradle module metadata (`.module`)
 * points to that of the library itself. That names its metadata jar: one klib per source set of the library. That jar is unpacked into
 * [work], as the Kotlin Gradle plugin does it for a `commonMain`. A metadata jar missing from the cache of the Toolchain is
 * downloaded from Maven Central.
 */
internal fun commonKlibs(jvmClasspath: List<Path>, work: Path): List<Path> = buildList {
    val roots = jvmClasspath.mapNotNull { rootModule(it) }.distinct()
    for (module in roots) {
        val metadata = Json.parseToJsonElement(module.readText()).jsonObject
        val common = metadata["variants"]?.jsonArray.orEmpty().map { it.jsonObject }.firstOrNull { variant ->
            val attributes = variant["attributes"] as? JsonObject
            attributes?.get("org.jetbrains.kotlin.platform.type")?.jsonPrimitive?.content == "common" &&
                attributes["org.gradle.usage"]?.jsonPrimitive?.content == "kotlin-metadata"
        } ?: continue
        val file = (common["files"] as? JsonArray)?.firstOrNull()?.jsonObject ?: continue
        val url = file["url"]!!.jsonPrimitive.content
        val cached = module.resolveSibling(url)
        val metadataJar = if (cached.exists()) cached else download(metadata, url, work / "downloads" / url)
        val unpacked = work / "klibs" / metadataJar.name.removeSuffix(".jar")
        if (unpack(metadataJar, "commonMain/", unpacked)) add(unpacked / "commonMain")
    }
}

/**
 * The Gradle module metadata of the library that [jar] is a part of: `arrow-core-jvm-2.3.0.jar` is the JVM part of `arrow-core`,
 * which its `.module` says with `component`. `null` for a jar without module metadata.
 */
private fun rootModule(jar: Path): Path? {
    val module = jar.resolveSibling(jar.name.removeSuffix(".jar") + ".module")
    if (!module.exists()) return null
    val url = Json.parseToJsonElement(module.readText()).jsonObject["component"]?.jsonObject?.get("url")?.jsonPrimitive?.content
    return if (url == null) module else module.resolveSibling(url).normalize().takeIf { it.exists() }
}

private fun download(metadata: JsonObject, url: String, to: Path): Path {
    if (to.exists()) return to
    val component = metadata["component"]!!.jsonObject
    val group = component["group"]!!.jsonPrimitive.content
    val name = component["module"]!!.jsonPrimitive.content
    val version = component["version"]!!.jsonPrimitive.content
    val remote = "https://repo.maven.apache.org/maven2/${group.replace('.', '/')}/$name/$version/$url"
    to.parent.createDirectories()
    to.writeBytes(URI(remote).toURL().readBytes())
    return to
}

/** Unpacks the entries of [jar] under [prefix] into [into]; `false` when it has none. */
private fun unpack(jar: Path, prefix: String, into: Path): Boolean {
    if ((into / prefix).isDirectory()) return true
    ZipFile(jar.toFile()).use { zip ->
        val entries = zip.entries().asSequence().filter { it.name.startsWith(prefix) }.toList()
        if (entries.isEmpty()) return false
        for (entry in entries) {
            val target = into.resolve(entry.name).normalize()
            check(target.startsWith(into)) { "${entry.name} of $jar is outside of its folder." }
            if (entry.isDirectory) {
                target.createDirectories()
            } else {
                target.parent.createDirectories()
                zip.getInputStream(entry).use { input -> target.toFile().outputStream().use { input.copyTo(it) } }
            }
        }
    }
    return true
}

/**
 * The documentation of the libraries on [classpath], for the links from a page to their declarations, and the [extra] roots of
 * a module. Dokka adds the standard library and the JDK itself. A library whose documentation has no `package-list` (OkHttp,
 * Okio) has no entry: Dokka cannot know which of its packages are there.
 */
internal fun externalLinks(classpath: List<Path>, extra: List<String>): List<ExternalLink> {
    val paths = classpath.map { it.toString().replace('\\', '/') }
    val known = KNOWN.filter { [fragment, _] -> paths.any { fragment in it } }.map { [_, link] -> link }
    return (known + extra.map { ExternalLink(it, it.removeSuffix("/") + "/package-list") }).distinct()
}

private val KNOWN: List<Pair<String, ExternalLink>> = [
    "/org/jetbrains/kotlinx/kotlinx-coroutines-" to dokkaSite("https://kotlinlang.org/api/kotlinx.coroutines/"),
    "/org/jetbrains/kotlinx/kotlinx-io-" to dokkaSite("https://kotlinlang.org/api/kotlinx-io/"),
    "/org/jetbrains/kotlinx/kotlinx-serialization-" to dokkaSite("https://kotlinlang.org/api/kotlinx.serialization/"),
    "/org/jetbrains/kotlinx/kotlinx-datetime" to dokkaSite("https://kotlinlang.org/api/kotlinx-datetime/"),
    "/io/arrow-kt/" to dokkaSite("https://apidocs.arrow-kt.io/"),
    "/dev/whyoleg/cryptography/" to dokkaSite("https://whyoleg.github.io/cryptography-kotlin/api/"),
    // Javadoc, which lists its packages in `element-list` since Java 10.
    "/io/netty/" to ExternalLink("https://netty.io/4.2/api/", "https://netty.io/4.2/api/element-list"),
]

private fun dokkaSite(url: String) = ExternalLink(url, url + "package-list")
