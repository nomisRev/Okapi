package http.openapi

import http.Endpoint
import http.HtmlDocument
import http.MediaType
import http.Method.GET
import http.Origin
import http.Request
import http.Route
import http.bytes
import http.docs.pathWords
import http.html
import http.ok
import http.openapi.Viewer.Redoc
import http.openapi.Viewer.Scalar
import http.openapi.Viewer.SwaggerUI
import http.server
import http.target
import kotlinx.io.bytestring.encodeToByteString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The browser files come from a pinned CDN release unless the application supplies an asset directory. */
sealed class Viewer(internal val cdn: String) {
    object Scalar : Viewer("https://cdn.jsdelivr.net/npm/@scalar/api-reference@1.89.0/dist/browser")
    object SwaggerUI : Viewer("https://cdn.jsdelivr.net/npm/swagger-ui-dist@5.36.0")
    object Redoc : Viewer("https://cdn.jsdelivr.net/npm/redoc@3.4.2/bundles")
}

/**
 * Publish a page at [path] and the selected API at `path/openapi.json`. Add the returned routes
 * to [routes] after describing them. Apply the same access policy to all of them with `around`.
 * [assets] is a trusted URL directory containing the viewer's browser files.
 */
fun documentation(
    path: String,
    info: ApiInfo,
    routes: List<Route>,
    viewer: Viewer = Scalar,
    servers: List<Origin> = [],
    serverPrefix: String = "",
    assets: String? = null,
): List<Route> = documentation(path, openApi(info, routes.map { it.operation }, servers, serverPrefix), viewer, assets)

/** Publish an existing document. The document and HTML are encoded once when the routes are built. */
fun documentation(
    path: String,
    document: JsonObject,
    viewer: Viewer = Scalar,
    assets: String? = null,
): List<Route> = buildList {
    val words = pathWords(path)
    val mount = words.joinToString("/")
    val directory = if (mount.isEmpty()) "." else "." + Request(GET, [words.last()]).target()
    // Resolve links relative to the page. A reverse proxy can prepend its own path to the whole service.
    add(page(mount, viewer.render(document, directory, assets)))
    val body = document.toString().encodeToByteString()
    add(Endpoint(GET, "$mount/openapi.json", ok(bytes(MediaType.Application.Json))).server { body })
    if (viewer == SwaggerUI) {
        // The callback is one level below the page, except when the page is at the root.
        val files = if (mount.isEmpty() || assets == null || assets.startsWith('/') || "://" in assets) assets
            else "../" + assets.removePrefix("./")
        add(page("$mount/oauth2-redirect.html", SwaggerUI.redirectPage(files)))
    }
}

private fun page(path: String, content: String): Route {
    val body = HtmlDocument(content.encodeToByteString())
    return Endpoint(GET, path, ok(html)).server { body }
}

/**
 * Render a standalone page. Write [document] to `openapi.json` in [directory] relative to the page.
 * For Swagger UI put [SwaggerUI.redirectPage] there too for OAuth2. [assets] is relative to each HTML page.
 */
fun Viewer.render(document: JsonObject, directory: String = ".", assets: String? = null): String {
    val title = ((document["info"] as? JsonObject)?.get("title") as? JsonPrimitive)?.content ?: "API"
    val files = (assets ?: cdn).trimEnd('/').escaped()
    val base = directory.trimEnd('/').escaped()
    val url = "$base/openapi.json"
    // Values supplied by the application are HTML text or quoted attributes, never JavaScript source.
    val content = when (this) {
        Scalar -> """
            <div id="app" data-url="$url"></div>
            <script src="$files/standalone.js"></script>
            <script>
              const app = document.getElementById("app")
              Scalar.createApiReference(app, {url: app.dataset.url, withDefaultFonts: false, telemetry: false})
            </script>
        """
        SwaggerUI -> """
            <link rel="stylesheet" href="$files/swagger-ui.css">
            <div id="app" data-url="$url" data-redirect="$base/oauth2-redirect.html"
                 data-methods="${document.submitMethods().escaped()}"></div>
            <script src="$files/swagger-ui-bundle.js"></script>
            <script>
              const config = document.getElementById("app").dataset
              $swaggerExamples
              const ui = SwaggerUIBundle({
                dom_id: "#app", url: config.url, validatorUrl: null,
                plugins: [examplePlugin],
                oauth2RedirectUrl: new URL(config.redirect, document.baseURI).href,
                supportedSubmitMethods: config.methods.split(" ")
              })
              // RFC 9700, 2.1.1 and RFC 7636, 4.2. The browser is a public client.
              ui.initOAuth({usePkceWithAuthorizationCodeGrant: true})
            </script>
        """
        Redoc -> """
            <redoc spec-url="$url" disable-telemetry="true"></redoc>
            <script type="module" src="$files/redoc.standalone.js"></script>
        """
    }
    return """<!doctype html>
<html>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${title.escaped()}</title>
</head>
<body>
${content.trimIndent()}
</body>
</html>"""
}

/** Swagger UI opens this page on the application's own origin at the end of an OAuth2 flow. */
fun SwaggerUI.redirectPage(assets: String? = null): String =
    """<!doctype html><meta charset="utf-8"><title>OAuth2</title><script src="${(assets ?: cdn).trimEnd('/').escaped()}/oauth2-redirect.js"></script>"""

// Swagger UI checks the method spelling against supportedSubmitMethods before offering Try it out.
private fun JsonObject.submitMethods(): String = buildSet {
    for (method in fixed) add(method.name.lowercase())
    for (item in (get("paths") as? JsonObject)?.values.orEmpty()) {
        val additional = (item as? JsonObject)?.get("additionalOperations") as? JsonObject
        if (additional != null) addAll(additional.keys)
    }
}.joinToString(" ")

private fun String.escaped(): String = replace("&", "&amp;").replace("<", "&lt;")
    .replace(">", "&gt;").replace("\"", "&quot;")
