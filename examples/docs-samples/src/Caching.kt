package samples.caching

import http.*
import http.cache.*
import kotlin.time.Duration.Companion.minutes

// --8<-- [start:endpoint]
@Parts
data class Catalogue(val shop: String, val conditions: Conditions = Conditions())

val path = "catalogues" / Path.string("shop")
val catalogue = Endpoint(Method.GET, path, conditional(text())) { shop ->
    Parts.Catalogue(shop = shop, conditions = conditions())
}
// --8<-- [end:endpoint]

// --8<-- [start:server]
class Snapshot(val revision: String, val render: () -> String)

fun catalogueRoute(snapshot: (String) -> Snapshot) = catalogue.server { request ->
    val view = snapshot(request.shop)
    val version = Validators(EntityTag.weak(view.revision))
    val metadata = CacheMetadata(version, CacheControl.maxAge(1.minutes))
    request.conditions.respond(metadata) { view.render() }
}
// --8<-- [end:server]

// --8<-- [start:client]
suspend fun checkCatalogue(client: HttpClient, shop: String, previous: Validators): Conditional<String> {
    val read = catalogue.client(client)
    return read(Catalogue(shop, Conditions.revalidate(previous)))
}
// --8<-- [end:client]

// --8<-- [start:cache]
fun cachedCatalogue(client: HttpClient): suspend (String) -> String {
    val get = Endpoint(Method.GET, path, ok(text()))
    val cached = client.with(cache(storage = memoryCache(maxEntries = 100)))
    return get.client(cached)
}
// --8<-- [end:cache]
