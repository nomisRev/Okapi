# Serve a page with Compose HTML

Run `./kotlin run -m server` from the repository root. Open the printed address to see
a profile, follow **Search by name**, then click the result to return to the profile.
Try `/users/99` on the same server to see the HTML error page.

## Describe the document in shared Kotlin

```kotlin
val detail = Endpoint(GET, "users" / Path.int("id"), ok(html), case(Status.NotFound, html))
val search = Endpoint(GET, "search", ok(html)) { Query.string("q") }
```

The JVM, Wasm and macOS clients can all use these declarations with just `http`.
The client of `detail` receives an `HtmlDocument` for 200 and raises one for 404.
The document holds the complete UTF-8 bytes. The body sends `text/html; charset=utf-8`
and preserves bytes on read. Use `html.limit(n)` to bound reads. Treat documents
from other applications as untrusted. Constructing an `HtmlDocument` does no sanitising.

## Render it on the JVM

The [views](../examples/example-compose-html/views/src/Pages.kt) use `http-compose-html`.
The [views module](../examples/example-compose-html/views/module.yaml) shows how to configure
the Compose compiler and repositories for the Compose HTML EAP.

```kotlin
val profile = composePage<User>("profile") { user ->
    Html {
        Head { Title { Text(user.name) } }
        Body {
            H1 { Text(user.name) }
            A(href = search.encode(user.name).target()) { Text("Search by name") }
        }
    }
}
```

Use `Text` and the attribute APIs for dynamic data. The endpoint encodes the link,
including spaces, ampersands and non-ASCII characters in the query.

The [server](../examples/example-compose-html/server/src/Main.kt) calls the view as an ordinary
function. It needs no Compose compiler plugin.

```kotlin
detail.server { id ->
    val user = users.find { it.id == id } ?: raise(missing(id))
    profile(user)
}
```

For a single use, call `composeDocument { Html { … } }`. Supply one `Html` root.
Compose writes the doctype. Leave `validateStrictly` unset for Compose's default
or pass `true` for strict validation.

Load data before rendering. Rendering runs synchronously on the calling thread.
Each call discards its Compose state changes, but changes to ordinary mutable objects
remain visible to other requests. Keep side effects out of the view.

The optional key lets Compose reuse renderer storage. Pick a stable key per template.
Never use a request URL, user ID or session ID. Omitting the key disables pooling.

Each render buffers the whole document before the handler returns. Budget memory
for concurrent pages. This lets Netty send the byte length and return an empty 500
if rendering fails. A HEAD request still renders the page.
