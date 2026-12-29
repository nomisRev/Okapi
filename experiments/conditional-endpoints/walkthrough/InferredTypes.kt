package flowers

import arrow.core.raise.Raise
import comparison.Catalogue
import comparison.Failure
import comparison.Selection
import http.*
import http.cache.*
import http.cache.experiment.ReadRequest
import http.cache.experiment.direct.*
import kotlin.time.Clock

// T is invariant. Infer it from a value already bound by Kotlin, then check it on the receiver.
private class Inferred<T>
private fun <T> inferred(@Suppress("UNUSED_PARAMETER") value: T) = Inferred<T>()
private fun <T> Inferred<T>.isExactly() = Unit

// Compile-only checks. No type here supplies an expected type to the application in FlowerShop.kt.
private fun checkInference(db: Flowers, clock: Clock, reader: Reader) {
    inferred(getCatalogue).isExactly<Endpoint<Selection, Failure, Catalogue>>()
    inferred(catalogue).isExactly<Endpoint<ReadRequest<Selection>, Failure, Conditional<Catalogue>>>()
    inferred(reader.read).isExactly<suspend Raise<Failure>.(Selection) -> Catalogue>()
    inferred(reader.inspect).isExactly<suspend Raise<Failure>.(ReadRequest<Selection>) -> Conditional<Catalogue>>()
    inferred(reader.validate).isExactly<suspend Raise<Failure>.(Selection, Conditions) -> Conditional<Catalogue>>()

    val ordinary = catalogue.server { [input, conditions] ->
        inferred(input).isExactly<Selection>()
        inferred(conditions).isExactly<Conditions>()
        db.lookup(input) { row ->
            val result = conditions.respond(row.metadata(clock)) { row.render() }
            inferred(result).isExactly<Conditional<Catalogue>>()
            result
        }
    }
    val managed = catalogue.server(unacceptable = Failure.Unacceptable) { input, negotiation ->
        inferred(this).isExactly<Raise<Failure>>()
        inferred(input).isExactly<Selection>()
        inferred(negotiation).isExactly<Responder>()
        db.lookup(input) { row ->
            inferred(row).isExactly<FlowerRow>()
            val fields = row.metadata(clock)
            val selected = negotiation.select(fields)
            val reply = selected.respond { row.render() }
            inferred(fields).isExactly<CacheMetadata>()
            inferred(selected).isExactly<Selected>()
            inferred(reply).isExactly<Reply<Catalogue>>()
            reply
        }
    }
    inferred(ordinary).isExactly<Route>()
    inferred(managed).isExactly<Route>()
}
