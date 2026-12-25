package http

import arrow.core.raise.Raise
import kotlin.jvm.JvmName
import kotlinx.coroutines.flow.Flow

// A part that every request of an API has, and that is no credential: a version in a header, a region in the query.
// It is said once, for every endpoint that has it: `fun <I, E, O> Endpoint<I, E, O>.versioned() = given(version)`.

fun <G, I, E, O> Given<G, I, E, O>.documented(
    summary: String? = documentation.summary,
    description: String? = documentation.description,
    tags: List<String> = documentation.tags,
    id: String? = documentation.id,
    deprecated: Boolean = documentation.deprecated,
): Given<G, I, E, O> = Given(part, endpoint.documented(summary, description, tags, id, deprecated))

/**
 * An [endpoint] that is given a [part] with every request. A client gives the [G] once, and not with every call,
 * and the handler of the server gets it as it is, before the input.
 *
 * Nothing is verified, so there is nothing like an [Authentication]: what a handler checks of it, it checks by a call.
 * A part that says who calls is a [Security], and its endpoint is [secured].
 */
class Given<G, I, E, O> internal constructor(val part: Part<G, InRequest>, val endpoint: Endpoint<I, E, O>) : Operation {
    override val method: Method get() = endpoint.method
    override val path: Path<*> get() = endpoint.path
    override val documentation: Documentation get() = endpoint.documentation

    init {
        // What the compiler cannot see is checked here, once, when the value is created.
        for (doc in part.docs) {
            check(doc.location != In.Body) {
                "$endpoint: an endpoint is given a header or a query parameter, and this part is a body. The body of a request is the input of its endpoint."
            }
            check(doc.location != In.Path) {
                "$endpoint: an endpoint is given a header or a query parameter, and this part is the capture '${doc.name}' of a path. A capture is the input of the endpoint with that path."
            }
        }
        (part.docs + endpoint.input.docs).requireDistinct("$endpoint: what it is given and the input together: the request")
    }

    /** The request a client sends for [input] with [given]. */
    fun encode(input: I, given: G): Request {
        val message = Outgoing()
        endpoint.input.write(input, message)
        part.write(given, message)
        return endpoint.request(message)
    }

    override fun describe(): String {
        val lines = endpoint.describe().lines()
        val given = part.docs.map { "  ${it.label}: ${it.type}${if (it.required) "" else " (optional)"}" }
        return (lines.take(1) + given + lines.drop(1)).joinToString("\n")
    }

    override fun toString(): String = endpoint.toString()
}

/** This endpoint with a part that every request has: `Endpoint(…).given(Header.int("Api-Version"))`. Several parts are one `Parts.Pair(…)`. */
fun <G, I, E, O> Endpoint<I, E, O>.given(part: Part<G, InRequest>): Given<G, I, E, O> = Given(part, this)

private fun <G, I, E, O> Given<G, I, E, O>.route(handler: suspend Raise<E>.(G, Incoming) -> O): Route = endpoint.route(this) { message ->
    handler(part.readOrRefuse(message), message)
}

/** The server: the handler gets what the endpoint is given, and then its input. */
fun <G, I, E, O> Given<G, I, E, O>.server(handler: suspend Raise<E>.(G, I) -> O): Route {
    val receive = endpoint.input.receiver()
    return endpoint.route(this) { message ->
        // Everything that cannot be read is told at once: what is given, and the input.
        var problems: List<Problem> = emptyList()
        val given = try {
            part.read(message)
        } catch (e: Rejected) {
            problems = e.problems
            null
        }
        val input = try {
            receive(message)
        } catch (e: Unreadable) {
            throw Unreadable(problems + e.problems)
        }
        if (problems.isNotEmpty()) throw Unreadable(problems)
        @Suppress("UNCHECKED_CAST")
        handler(given as G, input)
    }
}

/** An endpoint without an input: its handler takes what it is given alone. */
@JvmName("serverOfUnit")
fun <G, E, O> Given<G, Unit, E, O>.server(handler: suspend Raise<E>.(G) -> O): Route = route { given, _ -> handler(given) }

/** The client: the function that the endpoint is without the part. [given] is asked for every call. */
fun <G, I, E, O> Given<G, I, E, O>.client(http: HttpClient, given: suspend () -> G): suspend Raise<E>.(I) -> O {
    endpoint.requireWhole()
    return { input -> http.exchange(encode(input, given())) { endpoint.decode(it) } }
}

@JvmName("clientOfUnit")
fun <G, E, O> Given<G, Unit, E, O>.client(http: HttpClient, given: suspend () -> G): suspend Raise<E>.() -> O {
    endpoint.requireWhole()
    return { http.exchange(encode(Unit, given())) { endpoint.decode(it) } }
}

// A response that is a stream is read in a block: see [Streaming].

@JvmName("clientOfStream")
fun <G, I, E, A> Given<G, I, E, Flow<A>>.client(http: HttpClient, given: suspend () -> G): Streaming<I, E, Flow<A>> = streaming(http, given)

@JvmName("clientOfUnitStream")
fun <G, E, A> Given<G, Unit, E, Flow<A>>.client(http: HttpClient, given: suspend () -> G): Streaming<Unit, E, Flow<A>> = streaming(http, given)

/** The client that takes a block, for any such endpoint: see [Endpoint.streaming]. */
fun <G, I, E, O> Given<G, I, E, O>.streaming(http: HttpClient, given: suspend () -> G): Streaming<I, E, O> =
    Streaming(http, { input, handler -> handler(encode(input, given())) }, { endpoint.decode(it) })
