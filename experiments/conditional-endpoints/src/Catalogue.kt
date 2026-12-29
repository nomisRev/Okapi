package comparison

import arrow.core.raise.Raise
import http.*
import http.cache.*
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.yield
import kotlinx.serialization.Serializable

@Serializable
data class Catalogue(val shop: String, val product: String, val revision: Int)

enum class Failure { Missing, Unacceptable }

@OptIn(GeneratedApi::class)
val failures = oneOf<Failure>([
    only(case(Status.NotFound), Failure.Missing),
    only(case(Status.NotAcceptable), Failure.Unacceptable),
]) { when (it) {
    Failure.Missing -> 0
    Failure.Unacceptable -> 1
} }

val path = "catalogues" / Path.string("shop")
val language = Header.string("Accept-Language").default("en")
val vary = ["Accept-Language"]
val lifetime = CacheControl.maxAge(1.minutes)

/** Immutable view. The optional guard simulates a row valid only inside a read transaction. */
class Snapshot(val etag: EntityTag, val render: suspend () -> Catalogue)

class Store {
    var revision = 1
    var lookups = 0
    var renders = 0
    var closed = 0
    var strong = false

    context(errors: Raise<Failure>)
    fun snapshot(input: Selection, open: () -> Boolean = { true }): Snapshot {
        lookups++
        if (input.shop !in ["flowers", "books"]) errors.raise(Failure.Missing)
        // The fixture only offers two exact language names.
        val french = input.language == "fr"
        val product = when (input.shop) {
            "flowers" -> if (french) "tulipe" else "tulip"
            else -> if (french) "roman" else "novel"
        }
        val value = Catalogue(input.shop, product, revision)
        val version = "${value.shop}-${value.product}-${value.revision}"
        val tag = if (strong) EntityTag.strong(version) else EntityTag.weak(version)
        return Snapshot(tag) {
            yield()
            check(open()) { "The read transaction is closed" }
            renders++
            value
        }
    }

    context(errors: Raise<Failure>)
    suspend fun <T> transaction(input: Selection, read: suspend (Snapshot) -> T): T {
        var open = true
        try {
            return read(snapshot(input) { open })
        } finally {
            open = false
            closed++
        }
    }
}
