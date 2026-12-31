package http

import kotlin.reflect.KProperty

/** An independent-error endpoint with an ordinary shared request field. */
class GivenValue<G, S, I, O, T : EndpointValue<S, I, O, T>> internal constructor(
    val part: Part<G, InRequest>, val endpoint: T,
) : Operation {
    override val method get() = endpoint.method
    override val path get() = endpoint.path
    override val documentation get() = endpoint.documentation
    init {
        check(part.docs.none { it.location == In.Body || it.location == In.Path }) {
            "$endpoint: an endpoint is given a header or a query parameter; bodies and captures belong to its input."
        }
        (part.docs + endpoint.input.docs).requireDistinct("$endpoint: what it is given and the input together: the request")
    }
    fun encode(input: I, given: G): Request {
        val message = endpoint.input.written(input)
        part.write(given, message)
        return endpoint.definition.request(message)
    }
    fun documented(
        summary: String? = documentation.summary, description: String? = documentation.description,
        tags: List<String> = documentation.tags, id: String? = documentation.id,
        deprecated: Boolean = documentation.deprecated,
    ): GivenValue<G, S, I, O, T> = GivenValue(part, endpoint.documented(summary, description, tags, id, deprecated))
    override fun describe(): String {
        val lines = endpoint.describe().lines()
        val given = part.docs.map { "  ${it.label}: ${it.type}${if (it.required) "" else " (optional)"}" }
        return (lines.take(1) + given + lines.drop(1)).joinToString("\n")
    }
    override fun toString(): String = endpoint.toString()

    operator fun provideDelegate(owner: Any?, property: KProperty<*>): GivenValue<G, S, I, O, T> {
        val named = if (documentation.id == null) documented(id = property.name) else this
        if (owner is Group) owner.add(named)
        return named
    }

    operator fun getValue(owner: Any?, property: KProperty<*>): GivenValue<G, S, I, O, T> = this
}

internal suspend fun <G, I> readGiven(part: Part<G, InRequest>, receive: suspend (Incoming) -> I, message: Incoming): Pair<G, I> {
    var problems: List<Problem> = []
    val given = try { part.read(message) } catch (e: Rejected) { problems = e.problems; null }
    val input = try { receive(message) } catch (e: Unreadable) { throw Unreadable(problems + e.problems) }
    if (problems.isNotEmpty()) throw Unreadable(problems)
    @Suppress("UNCHECKED_CAST")
    return (given as G) to input
}
