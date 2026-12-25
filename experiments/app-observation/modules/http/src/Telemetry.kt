package http

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.withContext

/**
 * Who is told of every request that a server is given, of every call that a client makes, and of the work that an application names.
 *
 * A telemetry says what it wants to know of an exchange, and `http` says when: where the exchange begins, in which
 * context its handler and the stream of its response run, which route took it, and that it ends once. So a backend
 * writes none of that again, and two backends cannot disagree on it.
 *
 * [None] is told nothing and is never called: a server and a client without telemetry run the code that they ran before this file.
 * This file names no tracer and no meter. `http-otel` and `http-micrometer` are a [Telemetry] each, and `a + b` tells both.
 */
interface Telemetry {
    /** A request that a server is given, before anybody knows its route. `null`: nothing is to be told of it. */
    suspend fun server(request: Request): Exchange? = null

    /** A call of a client. [operation] is the endpoint that is called, and `null` for a request that was made by hand. */
    suspend fun client(operation: Operation?, request: Request): Exchange? = null

    /** [block] as a piece of work of the application with a name. Which request it is a part of is in the coroutine, and in no type. */
    suspend fun <A> span(name: String, block: suspend () -> A): A = block()

    /** One exchange, as a telemetry hears of it. `http` calls these, each at its time. */
    interface Exchange {
        /** In which the handler runs, and the producer of the stream of the response: a span that is the current one, for one. */
        val context: CoroutineContext get() = EmptyCoroutineContext

        /** The request as it goes on. A client's telemetry writes the headers of its trace here. */
        fun request(request: Request): Request = request

        /** A route took the request, and its handler runs next. Never called for a call of a client, nor for a request that no route takes. */
        fun routed(operation: Operation) {}

        /**
         * Once, when the exchange is over: when the body of [response] is, and not when its headers are known.
         * [response] is `null` when there is none. A server that failed is told the 500 that its engine answers, with [failure].
         * A body that its reader left unread to the end is no failure.
         */
        fun end(response: Response?, failure: Throwable?)
    }

    companion object None : Telemetry
}

/** Both: `this` is told first, and hears the end last. */
operator fun Telemetry.plus(inner: Telemetry): Telemetry = when {
    this === Telemetry.None -> inner
    inner === Telemetry.None -> this
    else -> Both(this, inner)
}

private class Both(val outer: Telemetry, val inner: Telemetry) : Telemetry {
    override suspend fun server(request: Request): Telemetry.Exchange? = both(outer.server(request), inner.server(request))

    override suspend fun client(operation: Operation?, request: Request): Telemetry.Exchange? =
        both(outer.client(operation, request), inner.client(operation, request))

    override suspend fun <A> span(name: String, block: suspend () -> A): A = outer.span(name) { inner.span(name, block) }

    private fun both(first: Telemetry.Exchange?, second: Telemetry.Exchange?): Telemetry.Exchange? = when {
        first == null -> second
        second == null -> first
        else -> object : Telemetry.Exchange {
            override val context: CoroutineContext = first.context + second.context
            override fun request(request: Request): Request = second.request(first.request(request))
            override fun routed(operation: Operation) {
                first.routed(operation)
                second.routed(operation)
            }

            override fun end(response: Response?, failure: Throwable?) = try {
                second.end(response, failure)
            } finally {
                first.end(response, failure)
            }
        }
    }
}

/** A piece of the application's own work, told to the telemetry in the context: `span("purge") { store.purge(before) }`. */
context(telemetry: Telemetry)
suspend fun <A> span(name: String, block: suspend () -> A): A = telemetry.span(name, block)

/**
 * This handler, and [telemetry] told of every request that it is given. What is inside is inside the span and the timer
 * of the request, so this goes around the middleware: `routes(…).with(cors).with(telemetry)`.
 */
fun HttpHandler.with(telemetry: Telemetry): HttpHandler {
    if (telemetry === Telemetry.None) return this
    val handler = this
    return { request ->
        val heard = telemetry.server(request)
        if (heard == null) handler(request) else heard.around(request, server = true, whenOver = null, handler)
    }
}

private val FAILED = Response(Status.InternalServerError)

/**
 * The life of an exchange, written once. [next] runs in the context of the exchange, and so does the producer of the
 * stream of its response. The exchange ends once: with the response when its body is over, or with what [next] threw.
 *
 * @param whenOver for a client: tells when the call is over, which is the end of an exchange whose stream nobody read.
 */
@OptIn(ExperimentalAtomicApi::class)
internal suspend fun Telemetry.Exchange.around(request: Request, server: Boolean, whenOver: (suspend (() -> Unit) -> Unit)?, next: HttpHandler): Response {
    val heard = this
    val told = AtomicBoolean(false)
    fun end(response: Response?, failure: Throwable?) {
        if (told.compareAndSet(false, true)) heard.end(response, failure)
    }
    // Whose cancellation is the failure of the exchange: this coroutine's. A reader that left, or a stream that was discarded, is cancelled as well, and failed nothing.
    val exchange = currentCoroutineContext()[Job]
    val context = context
    // A call of a client is an exchange of its own: nobody is told a route for it. See `Routed`.
    val within = if (server) context + Routed(heard::routed) else context
    val response = try {
        if (within === EmptyCoroutineContext) next(request(request)) else withContext(within) { next(request(request)) }
    } catch (e: Throwable) {
        val cancelled = e is CancellationException && exchange?.isActive == false
        // An engine answers 500 for a handler that throws (docs/engines.md): the telemetry is told what the caller is.
        end(if (server && !cancelled) FAILED else null, e)
        throw e
    }
    val body = response.body as? Content.Stream ?: return response.also { end(it, null) }
    whenOver?.invoke { end(response, null) }
    // `flowOn` with no dispatcher in it changes the context of the producer, and puts no buffer between it and its reader.
    val chunks = body.chunks.flowOn(context).onCompletion { failure ->
        end(response, failure.takeUnless { it is CancellationException && exchange?.isActive != false })
    }
    return response.copy(body = Content.Stream(body.length, chunks))
}

/** Who is told the route of the request that this coroutine answers. It is told once: the first route that takes the request is its route. */
internal class Routed(@Volatile var tell: ((Operation) -> Unit)?) : AbstractCoroutineContextElement(Routed) {
    companion object Key : CoroutineContext.Key<Routed> {
        /** For the calls of a client inside a request: they are exchanges of their own. */
        val Nobody = Routed(null)
    }
}

/** Said by a route that takes a request, before its handler runs. */
internal suspend inline fun routed(operation: Operation) {
    val told = currentCoroutineContext()[Routed] ?: return
    val tell = told.tell ?: return
    told.tell = null
    tell(operation)
}
