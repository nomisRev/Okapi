package http

import arrow.core.raise.Raise
import arrow.core.raise.recover
import kotlin.reflect.KProperty

/** Already encoded HTTP responses cross the existing authentication interpreter. */
internal class Encoded(private val output: Output<*>) : Output<Response>() {
    override val cases get() = output.cases
    override fun encode(value: Response, accept: List<String>) = value
    override fun select(value: Response): Case<Response> = error("Encoded responses are written directly")
    override fun decoder(status: Status): (suspend (Response) -> Response)? = error("Use the declared codecs")
}

internal class DirectFailures<A>(private val access: Output<A>, private val all: List<Output<*>>) : Output<A>() {
    override val cases = all.flatMap { it.cases }
    init {
        check(cases.map { it.status }.distinct().size == cases.size) { "Two errors declare the same status." }
        check(all.count { it.handlesMalformed } <= 1) { "Two answers for malformed requests." }
    }
    override val unreadable get() = access.unreadable
    override val handlesMalformed get() = all.any { it.handlesMalformed }
    override fun select(value: A) = access.select(value)
    override fun decoder(status: Status) = access.decoder(status)
    override fun malformedResponse(problems: List<Problem>, accept: List<String>): Response? =
        all.firstNotNullOfOrNull { it.malformedResponse(problems, accept) }
}

class DirectEndpoint<C, I, A, X, Y, Z, O> internal constructor(
    internal val wire: Secured<C, I, A, Response>,
    val access: Output<A>, val first: Output<X>, val second: Output<Y>, val third: Output<Z>, val output: Output<O>,
) : Operation by wire {
    val operation: Operation get() = wire
    val security get() = wire.security
    fun encode(input: I, credential: C) = wire.encode(input, credential)
    fun stepUp(required: StepUp) = copy(wire.stepUp(required))
    /** Experimental example selector: the codec must be one declared by this endpoint. */
    fun <E> errorExample(using: Output<E>, value: E, name: String = "default", accept: List<String> = []): DirectEndpoint<C, I, A, X, Y, Z, O> {
        require(using === access || using === first || using === second || using === third)
        val sample = using.sample(value, name, accept)
        check(documentation.examples.none { it.overlaps(sample) }) { "Duplicate example" }
        val endpoint = wire.endpoint.documented(documentation.copy(examples = documentation.examples + sample))
        return copy(Secured(wire.security, wire.scopes, endpoint, wire.stepUp))
    }
    private fun copy(wire: Secured<C, I, A, Response>) = DirectEndpoint(wire, access, first, second, third, output)
    operator fun provideDelegate(owner: Any?, property: KProperty<*>): DirectEndpoint<C, I, A, X, Y, Z, O> {
        val named = if (documentation.id == null) copy(wire.documented(id = property.name)) else this
        if (owner is Group) owner.add(named)
        return named
    }
    operator fun getValue(owner: Any?, property: KProperty<*>) = this
}

fun <C, P, I, A, X, Y, Z, O> DirectEndpoint<C, I, A, X, Y, Z, O>.server(
    authentication: Authentication<C, P, A>,
    handler: suspend context(Raise<A>, Raise<X>, Raise<Y>, Raise<Z>) (P, I) -> O,
): Route {
    val receive = wire.endpoint.input.receiver()
    val route = wire.route(authentication) { principal, message ->
        val auth = this
        val accept = message.headers.all("Accept")
        recover({
            val x = this
            recover({
                val y = this
                recover({
                    val value = handler(auth, x, y, this, principal, receive(message))
                    message.finishMultipart?.invoke()
                    output.encode(value, accept)
                }) { z: Z -> third.encode(z, accept) }
            }) { y: Y -> second.encode(y, accept) }
        }) { x: X -> first.encode(x, accept) }
    }
    return Route(this, handle = route.handle)
}

fun <C, I, A, X, Y, Z, O> DirectEndpoint<C, I, A, X, Y, Z, O>.client(
    http: HttpClient,
): suspend context(Raise<A>, Raise<X>, Raise<Y>, Raise<Z>) (I) -> O {
    wire.endpoint.requireWhole()
    val call: suspend (Raise<A>, Raise<X>, Raise<Y>, Raise<Z>, I) -> O = { a, x, y, z, input ->
        wire.exchange(http, input) { response ->
            if (response.status == Status.Unauthorized) StepUp.asked(response.headers)?.let {
                response.body.discard()
                throw StepUpRequired(it)
            }
            access.decoder(response.status)?.let { a.raise(it(response)) }
            first.decoder(response.status)?.let { x.raise(it(response)) }
            second.decoder(response.status)?.let { y.raise(it(response)) }
            third.decoder(response.status)?.let { z.raise(it(response)) }
            output.decode(response)
        }
    }
    return call
}
