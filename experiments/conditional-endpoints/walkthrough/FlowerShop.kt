package flowers

import comparison.*
import http.*
import http.cache.*
import http.cache.experiment.direct.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

// 1. One contract for the application, the server and both clients.
val getCatalogue = Endpoint(
    Method.GET, "catalogues" / Path.string("shop"), ok(json<Catalogue>()), failures,
) { shop ->
    Parts.Selection(shop, Header.string("Accept-Language").default("en"))
}

val catalogue = getCatalogue.conditional()

// 2. B. A service that always serves the identity representation.
fun identity(db: Flowers, clock: Clock) = catalogue.server { [input, conditions] ->
    db.lookup(input) { row ->
        conditions.respond(row.metadata(clock)) { row.render() }
    }
}

// 3. B + D. The alternative below uses the proposed server overload.
fun negotiated(db: Flowers, clock: Clock) = catalogue.server(
    unacceptable = Failure.Unacceptable,
) { input, negotiation ->
    db.lookup(input) { row ->
        val fields = row.metadata(clock)
        val selected = negotiation.select(fields)
        selected.respond { row.render() } // Inferred handler result: Reply<Catalogue>
    }
}

// Same handler in short form with the earlier name.
fun shorthand(db: Flowers, clock: Clock) = catalogue.responding(Failure.Unacceptable) { input, respond ->
    db.lookup(input) { row ->
        respond(row.metadata(clock)) { row.render() }
    }
}

fun FlowerRow.metadata(clock: Clock) = CacheMetadata(
    validators = Validators(tag),
    control = CacheControl.maxAge(1.minutes),
    vary = ["Accept-Language"],
    date = clock.now(),
)

// 4. All three functions use one private cache. Explicit conditions pass through.
class Reader(http: HttpClient, clock: Clock) {
    private val shared = http.with(cache(clock = clock))
    val read = catalogue.valueClient(shared)
    val inspect = catalogue.client(shared)
    val validate = catalogue.conditionalClient(shared)
}
