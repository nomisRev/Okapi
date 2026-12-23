package dokka.mkdocs.site

import org.jetbrains.amper.plugins.Configurable

@Configurable
interface SiteSettings {
    /** The names of the modules on the site, in this order. Each has `dokka-mkdocs: enabled`. */
    val modules: List<String>
}
