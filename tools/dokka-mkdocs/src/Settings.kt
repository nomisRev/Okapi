package dokka.mkdocs

import org.jetbrains.amper.plugins.Configurable

@Configurable
interface DokkaSettings {
    /** Files relative to the module to analyse without publishing their declarations. */
    val suppressedFiles: List<String> get() = emptyList()

    /** Publish only src even when this module also has platform implementations. */
    val commonOnly: Boolean get() = false

    /**
     * The documentation of other libraries, which pages link to: the root of each, where Dokka finds its `package-list`.
     * Those of kotlinx.coroutines, kotlinx-io, kotlinx.serialization, kotlinx-datetime, Arrow and Netty are linked to when they
     * are on the classpath, and the standard library and the JDK always.
     */
    val links: List<String> get() = emptyList()
}
