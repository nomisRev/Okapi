package comparison

import arrow.core.raise.Raise
import http.*
import http.cache.*
import http.cache.experiment.*

// A. Today's API. KSP combines the capture and both sets of headers.
val explicit = Endpoint(Method.GET, path, conditional(json<Catalogue>()), failures) { shop ->
    Parts.RequestA(shop = shop, language = language, conditions = conditions())
}.documented(id = "catalogue")

fun explicitRoute(store: Store) = explicit.server { input ->
    val view = store.snapshot(Selection(input.shop, input.language))
    val metadata = CacheMetadata(Validators(view.etag), lifetime, vary)
    input.conditions.respond(metadata) { view.render() }
}.around { compression(gzip()) }

// B. Transform an existing endpoint. Its ordinary input knows only the catalogue.
val catalogue = Endpoint(Method.GET, path, ok(json<Catalogue>()), failures) { shop ->
    Parts.Selection(shop = shop, language = language)
}.documented(id = "catalogue").conditional()

fun transformedRoute(store: Store) = catalogue.server { input, conditions ->
    val view = store.snapshot(input)
    val metadata = CacheMetadata(Validators(view.etag), lifetime, vary)
    conditions.respond(metadata) { view.render() }
}.around { compression(gzip()) }

// C. Same contract as B. The handler returns a description to the interpreter.
fun versionedRoute(store: Store) = catalogue.versioned(Failure.Unacceptable) { input ->
    val view = store.snapshot(input)
    Representation(view.etag, lifetime, vary) { view.render() }
}

// B with the same negotiation as C. Keep render inside the handler's read scope.
fun scopedRoute(store: Store) = catalogue.responding(Failure.Unacceptable) { input, respond ->
    store.transaction(input) { view ->
        respond(view.etag, lifetime, vary) { view.render() }
    }
}

// One endpoint gives three client functions, all with the same typed application errors.
class Clients(client: HttpClient) {
    val read: suspend Raise<Failure>.(Selection) -> Catalogue = catalogue.client(client)
    val cached = catalogue.client(client.with(cache()))
    val check = catalogue.conditionalClient(client)
}
