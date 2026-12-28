package http

import arrow.core.raise.Raise
import arrow.core.raise.recover
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.jvm.JvmName
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// A server answers with a response, and its engine reads that response to its end: always, and nobody else does.
// A client is the other side, and there the reader is the code that asked. A response of which the body is a stream is a connection,
// so a response that is handed out and not read is a connection that is held.
//
// That is why a client is not the bare function. It hands a response over in two ways, and there is no third:
// - whole: the body is read to its end before the call returns, and nothing is held after it;
// - to a block: the response is there for as long as the block runs, and its stream is over when the block is.

private const val OVER =
  "This stream was given to a block, and that block is over. The stream of a response is read inside its block."

private const val OUTSIDE =
  "A client was called from a coroutine that is not a part of its call. " +
    "A middleware calls the handler that comes after it in the coroutine that it was called in, or in a child of it."

/**
 * One call of a client: a request, and every stream that was opened to answer it. A middleware can open more than one,
 * as a retry does. The streams belong to the call, and they are over when the call is.
 *
 * The call is in the coroutine, as a `Job` is, so a middleware stays a function of a handler and does not pass the call along.
 */
@OptIn(ExperimentalAtomicApi::class)
private class Exchange : AbstractCoroutineContextElement(Exchange) {
  companion object Key : CoroutineContext.Key<Exchange>

  private class Opened(val body: Content.Stream) {
    var begun = false
    var collecting: Job? = null
    var guarded: Content.Stream? = null
  }

  private sealed interface State
  private object Closed : State
  private class Tracking : State {
    val mutex = Mutex()
    var opened: ArrayList<Opened>? = null

    fun record(stream: Opened) {
      (opened ?: ArrayList<Opened>(1).also { opened = it }) += stream
    }

    // Once the engine hands us a resource, cancellation must not strand it in the lock queue.
    // The critical section never suspends. Only a contended registration needs a context change.
    suspend inline fun <A> register(crossinline block: () -> A): A {
      if (!mutex.tryLock()) return contended { block() }
      try {
        return block()
      } finally {
        mutex.unlock()
      }
    }

    private suspend fun <A> contended(block: () -> A): A =
      withContext(NonCancellable) { mutex.withLock { block() } }
  }

  // null -> Tracking -> Closed, or null -> Closed on a call with nothing to release.
  private val state = AtomicReference<State?>(null)
  private val over: Boolean get() = state.load() === Closed

  private fun tracking(): Tracking? {
    val current = state.load()
    if (current != null) return current as? Tracking
    val fresh = Tracking()
    return if (state.compareAndSet(null, fresh)) fresh else state.load() as? Tracking
  }

  /** What the engine is still sending: see [callWaitsFor]. Most calls have none. */
  private var rests: ArrayList<Deferred<Unit>>? = null

  suspend fun add(rest: Deferred<Unit>) {
    val tracking = tracking()
    val late = tracking == null || tracking.register {
      over.also { if (!it) (rests ?: ArrayList<Deferred<Unit>>(1).also { new -> rests = new }) += rest }
    }
    if (late) rest.cancel()
  }

  /** After [end], when nothing is added any more: the block has its result, and the call has it when the requests are sent. */
  suspend fun rest() {
    val waited = rests ?: return
    try {
      waited.forEach { it.await() }
    } catch (e: Throwable) {
      giveUp()
      throw e
    }
  }

  fun giveUp() {
    rests?.forEach { it.cancel() }
  }

  /** [body] as the call hands it on: the same chunks, for as long as the call goes on. */
  suspend fun own(body: Content.Stream): Content.Stream {
    val stream = Opened(body)
    val guarded = Content.Stream(body.length, flow {
      try {
        coroutineScope {
          val collecting = coroutineContext.job
          val tracking = state.load() as? Tracking ?: throw StreamOver(OVER)
          tracking.mutex.withLock {
            if (over) throw StreamOver(OVER)
            stream.begun = true
            stream.collecting = collecting
          }
          body.chunks.collect { emit(it) }
        }
      } catch (e: CancellationException) {
        if (!over) throw e
        // The call ended under a collector that is not a part of it. That collector was not cancelled: it made a mistake.
        currentCoroutineContext().ensureActive()
        throw StreamOver(OVER)
      }
    })
    stream.guarded = guarded
    val tracking = tracking()
    val late = tracking == null || tracking.register { over.also { if (!it) tracking.record(stream) } }
    // Opened after the call ended, by a coroutine that kept its context: nothing else would give it back.
    if (late) withContext(NonCancellable) { body.discard() }
    return guarded
  }

  suspend fun <A> read(response: Response, block: suspend (Response) -> A): A =
    if (response.body is Content.Stream) readStream(response, block) else block(response.copy())

  private suspend fun <A> readStream(response: Response, block: suspend (Response) -> A): A =
    block(response.copy(body = handed(response.body)))

  suspend fun readStream(response: Response): Response =
    response.copy(body = handed(response.body).whole(Long.MAX_VALUE))

  /** What the block gets. A stream that a middleware made is over with the call too, like one that the engine opened. */
  suspend fun handed(body: Content): Content {
    if (body !is Content.Stream) return body
    val tracking = state.load() as? Tracking
    if (tracking != null && tracking.register { tracking.opened.orEmpty().any { it.guarded === body } }) return body
    return own(body)
  }

  /**
   * A collection that is still going on is ended, and that is how an engine learns that its stream is no longer wanted.
   * A stream that nobody began to collect is begun and ended here, for the same reason.
   */
  suspend fun end() {
    // Close before looking for work. If a registration saw the call open under the lock,
    // take that same lock before reading its writes, including the uploads used by rest and giveUp.
    val tracking = state.exchange(Closed) as? Tracking ?: return
    if (!tracking.mutex.tryLock()) return tracking.ending(wait = true)
    tracking.mutex.unlock()
    if (tracking.opened.orEmpty().all { it.collecting?.isCompleted == true }) return
    tracking.ending(wait = false)
  }

  private suspend fun Tracking.ending(wait: Boolean) = withContext(NonCancellable) {
    // Once Closed and past the last writer, neither registrations nor collectors can change these fields.
    if (wait) mutex.withLock { }
    for (stream in opened.orEmpty()) {
      stream.collecting?.cancelAndJoin()
      if (!stream.begun) stream.body.discard()
    }
  }
}

/**
 * For an engine: the call that this coroutine is a part of returns when [rest] is done, and not when its block is. It is how a request that
 * is answered before it is all sent is sent to its end, while the block has the response already.
 * A [rest] that fails fails the call. When the block fails, or the call is cancelled, [rest] is cancelled. It has to end by itself: nothing here bounds it.
 */
suspend fun callWaitsFor(rest: Deferred<Unit>) {
  (currentCoroutineContext()[Exchange] ?: error(OUTSIDE)).add(rest)
}

/** The handler of a client, with its calls recorded: what the private constructor takes, so that it is not the public one. */
private class Recorded(val handler: HttpHandler)

/** What a client was given for [security]: [send] makes every call that needs it. */
private class Credential(
  val security: Security<*, *>,
  val send: suspend (Call<Any?>) -> Response,
  val handshake: (suspend (Origin) -> WebSocketCredential<Any?>)?,
)

/**
 * One call of an endpoint that is secured, before its credential is written: what [HttpClient.with] hands to the block that sends it.
 * `call.send(token)` is the call with that credential. A block may send it again, with another credential, when the first
 * answer says so: a request whose body is a stream is sent once, and the block is who knows.
 */
class Call<in C> internal constructor(private val encode: (C) -> Request, private val handler: HttpHandler) {
  /**
   * The answer to this call with [credential]. [around] sees the request as it is sent, with the credential in it, and
   * no request of another call: it is where a credential adds what is said about one request, such as a proof of a key.
   */
  suspend fun send(credential: C, around: Middleware? = null): Response = (around?.invoke(handler) ?: handler)(encode(credential))
}

/**
 * An HTTP client: a handler with a server at its other end. An engine makes one, `nettyClient("https://api.example.com")`,
 * and a handler in memory is one too: `HttpClient(routes(…))`, which is how an API is tested without a network.
 *
 * It answers a request in two ways:
 *
 * - `client(request)` is the whole response. Its body is read to its end before the call returns.
 * - `client.exchange(request) { response -> … }` is the response as it arrives, for a body that is too large to hold or that has no end.
 *   The stream of the body is read inside the block. When the block ends, however it ends, the stream is over and its connection is given back.
 *
 * So a response does not hold a connection after the call that asked for it, and there is nothing to close.
 * A typed client is made of one: `UserApi.get.client(client)`. And with one in the context an endpoint is called as it is:
 * `context(client) { UserApi.get(7) }`.
 *
 * A client is given the credential of a security once, `client.with(bearer) { token() }`, and every call of an endpoint that
 * is secured with it sends that.
 */
class HttpClient private constructor(
  private val wire: Recorded,
  private val credentials: List<Credential>,
  private val webSockets: WebSocketClient?,
  private val socketOrigin: Origin?,
) {
  /**
   * [handler] answers the requests. When the body of an answer is a stream, the stream holds what [handler] opened for it
   * until its collection ends: that is all that an engine has to do. As an engine, it sends no body to a `HEAD`, nor with
   * a status 1xx, 204 or 304 (docs/engines.md, B5).
   */
  constructor(handler: HttpHandler) : this(null, handler)

  /** An engine can also open a connection for [webSocket]. */
  constructor(webSockets: WebSocketClient?, wire: HttpHandler) : this(webSockets, null, wire)

  /** Resolve the socket destination before asking for a credential. */
  constructor(webSockets: WebSocketClient?, origin: Origin?, wire: HttpHandler) : this(
    // The handler says what it opened to the call that it is a part of.
    Recorded { request ->
      val exchange = currentCoroutineContext()[Exchange] ?: error(OUTSIDE)
      val response = wire(request)
      val code = response.status.code
      if (request.method == Method.HEAD || code in 100..199 || code == 204 || code == 304) {
        response.body.discard()
        return@Recorded if (response.body === Content.Empty) response else response.copy(body = Content.Empty)
      }
      when (val body = response.body) {
        is Content.Stream -> response.copy(body = exchange.own(body))
        else -> response
      }
    },
    [],
    webSockets,
    origin,
  )

  /**
   * Connect to the path and origin of a bodyless GET. The engine selects the handshake
   * (RFC 6455, 4.1 or RFC 8441, 5) and closes the socket when [block] ends, even on cancellation.
   * This calls the engine directly. HTTP middleware and typed endpoint credentials apply
   * only to HTTP exchanges. Supply any required headers on [request] where supported.
   */
  suspend fun <A> webSocket(
    request: Request,
    maxMessageBytes: Int = 65536,
    block: suspend WebSocket.() -> A,
  ): A = webSocket(request, maxMessageBytes, null, block)

  internal suspend fun <A> webSocket(
    request: Request,
    maxMessageBytes: Int,
    proof: WebSocketHandshake?,
    block: suspend WebSocket.() -> A,
  ): A {
    require(request.method == Method.GET && request.body === Content.Empty) { "A WebSocket needs a GET without a body" }
    require(maxMessageBytes > 0) { "A WebSocket message limit must be positive" }
    val client = checkNotNull(webSockets) { "This client cannot open a WebSocket" }
    val target = if (request.origin == null && socketOrigin != null) request.copy(origin = socketOrigin) else request
    return client.openSocket(target, maxMessageBytes, proof, block)
  }

  /** The whole response to [request]: a body that arrives as a stream is read to its end, however long it is. */
  suspend operator fun invoke(request: Request): Response =
    runExchange { exchange ->
      val response = wire.handler(request)
      if (response.body is Content.Stream) exchange.readStream(response) else response.copy()
    }

  /**
   * The response to [request] for as long as [read] runs, and what [read] made of it.
   *
   * The stream of the body is collected inside [read], once. After [read] the stream is over: whether it was read to its end,
   * left in the middle or never begun, and also when [read] failed or was cancelled. A stream that is carried out of [read]
   * fails when it is collected. The same holds for a response that a middleware got and did not hand on.
   *
   * A request that is not all sent when [read] is over can still be sent to its end before this returns: its engine says when.
   */
  suspend fun <A> exchange(request: Request, read: suspend (Response) -> A): A =
    runExchange { exchange -> exchange.read(wire.handler(request), read) }

  /** As [exchange], for a call that [send] makes of the handler of this client: once, or again. */
  internal suspend fun <A> exchange(send: suspend (HttpHandler) -> Response, read: suspend (Response) -> A): A =
    runExchange { exchange -> exchange.read(send(wire.handler), read) }

  private suspend inline fun <A> runExchange(crossinline call: suspend (Exchange) -> A): A {
    val exchange = Exchange()
    val result = try {
      withContext(exchange) { call(exchange) }
    } catch (e: Throwable) {
      exchange.end()
      exchange.giveUp()
      throw e
    }
    exchange.end()
    exchange.rest()
    return result
  }

  /**
   * This client inside [middleware]: the same [Middleware] that goes around a server. The first one is the outermost.
   * `client.with(logged, retried(2))` logs a call once, and not each attempt.
   */
  fun with(vararg middleware: Middleware): HttpClient = HttpClient(Recorded(wire.handler.with(*middleware)), credentials, webSockets, socketOrigin)

  /**
   * This client with the credential of [security]: a call of an endpoint that is secured with [security] sends what [credential] gives.
   * `nettyClient("https://api.example.com").with(bearer) { token() }`.
   *
   * [credential] is asked for every such call, so a token that has run out is renewed there. Given a second time for the same
   * security, it takes the place of the first. An endpoint that is secured with a security that the client was given nothing for
   * cannot be called with the client in the context: that is an [IllegalStateException] when the call is made. A credential
   * that may be missing, `bearer.optional()`, is the one of `bearer` when the client was given that, and else none is sent.
   */
  fun <C> with(security: Security<C, Security.Kind>, credential: suspend () -> C): HttpClient =
    sending(security, {
      // A raw string cannot tell us whether the token is bound, even if the API also takes bearer tokens.
      check(security.scheme !is DPoP) { "A DPoP WebSocket needs a provider that knows the token type" }
      WebSocketCredential(credential())
    }) { call -> call.send(credential()) }

  /**
   * This client with the credential of [security], and with how a call that has it is sent: [send] is given every call of an
   * endpoint that is secured with [security], and no other request of the client. It is for a credential that is more than a value:
   *
   * ```
   * client.sending(bearer) { call ->
   *     val first = call.send(token())
   *     if (first.status == Status.Unauthorized) call.send(renewed()) else first
   * }
   * ```
   *
   * The block knows which credential it wrote into which request, so it need not read one back from a request, and two
   * securities of one client never see each other's calls. A response that it does not return is over: see [exchange].
   */
  fun <C> sending(security: Security<C, Security.Kind>, send: suspend (Call<C>) -> Response): HttpClient =
    sending(security, null, send)

  /** [handshake] supplies a credential once. The HTTP [send] policy may retry and cannot own a socket. */
  fun <C> sending(
    security: Security<C, Security.Kind>,
    handshake: (suspend (Origin) -> WebSocketCredential<C>)?,
    send: suspend (Call<C>) -> Response,
  ): HttpClient =
    HttpClient(wire, credentials.filterNot { it.security == security } + Credential(security, send, handshake), webSockets, socketOrigin)

  @Suppress("UNCHECKED_CAST") // The credential and the security are registered together.
  internal fun <C> handshake(security: Security<C, Security.Kind>): (suspend () -> WebSocketCredential<C>)? {
    val found = credentials.firstOrNull { it.security == security } ?: return null
    val supply = checkNotNull(found.handshake) { "No WebSocket credential was supplied for $security" }
    val origin = checkNotNull(socketOrigin) { "A WebSocket credential needs a client with a configured origin" }
    return { supply(origin) as WebSocketCredential<C> }
  }

  /** How this client sends a call of [security], or `null` when it was given nothing for it. */
  @Suppress("UNCHECKED_CAST") // `sending` takes a block of the type of its security.
  internal fun <C> sender(security: Security<C, Security.Kind>): (suspend (Call<C>) -> Response)? =
    credentials.firstOrNull { it.security == security }?.send as (suspend (Call<C>) -> Response)?
}

/**
 * The client of an endpoint whose response is a stream. It is called with the block that reads the stream:
 * `export { users -> users.collect { … } }`, and with the input first when there is one: `tail(id) { lines -> lines.first() }`.
 *
 * The stream is read inside the block, and it is over when the block is: see [HttpClient.exchange]. What the block returns is the result of the call.
 * An error of the endpoint is raised before the block is called, so the block only sees a response that succeeded.
 *
 * It mirrors a server: there the handler is the block in which the stream of a request can be read.
 */
class Streaming<I, E, O> internal constructor(
  private val http: HttpClient,
  private val send: suspend (I, HttpHandler) -> Response,
  private val decode: suspend context(Raise<E>) (Response) -> O,
) {
  internal suspend fun <R> call(input: I, onError: (E) -> Nothing, block: suspend (O) -> R): R =
    http.exchange({ send(input, it) }) { response ->
      recover({ block(decode(response)) }, onError)
    }
}

context(raise: Raise<E>)
suspend operator fun <I, E, O, R> Streaming<I, E, O>.invoke(input: I, block: suspend (O) -> R): R =
  call(input, { raise.raise(it) }, block)

/** An endpoint without an input takes the block alone. */
@JvmName("invokeWithoutInput")
context(raise: Raise<E>)
suspend operator fun <E, O, R> Streaming<Unit, E, O>.invoke(block: suspend (O) -> R): R =
  call(Unit, { raise.raise(it) }, block)

/** An endpoint that cannot fail needs no `Raise`. */
@JvmName("invokeTotal")
suspend operator fun <I, O, R> Streaming<I, Nothing, O>.invoke(input: I, block: suspend (O) -> R): R =
  call(input, { it }, block)

@JvmName("invokeTotalWithoutInput")
suspend operator fun <O, R> Streaming<Unit, Nothing, O>.invoke(block: suspend (O) -> R): R = call(Unit, { it }, block)
