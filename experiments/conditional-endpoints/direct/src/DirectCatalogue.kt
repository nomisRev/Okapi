package comparison

import http.*
import http.cache.*
import http.cache.experiment.direct.*

// A regular Endpoint. Use it as an Operation directly, or apply any existing interpreter.
val direct = Endpoint(Method.GET, path, ok(json<Catalogue>()), failures) { shop ->
    Parts.Selection(shop = shop, language = language)
}.documented(id = "catalogue").conditional()

// B. The application owns selection. This route serves only the identity representation.
fun identityRoute(store: Store) = direct.server { [input, conditions] ->
    store.transaction(input) { view ->
        conditions.respond(CacheMetadata(Validators(view.etag), lifetime, vary)) { view.render() }
    }
}

// B + D. The handler decides when to select and how long the transaction remains open.
fun directRoute(store: Store) = direct.responding(Failure.Unacceptable) { input, respond ->
    store.transaction(input) { view ->
        respond(CacheMetadata(Validators(view.etag), lifetime, vary)) { view.render() }
    }
}

// Same server with visibility into request directives and the actual decision, even on a hit.
fun observedRoute(store: Store, observe: (Conditions, Selected) -> Unit) =
    direct.responding(Failure.Unacceptable) { input, respond ->
        store.transaction(input) { view ->
            val selected = respond.select(CacheMetadata(Validators(view.etag), lifetime, vary))
            observe(respond.conditions, selected)
            selected.respond { view.render() }
        }
    }
