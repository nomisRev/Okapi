package http

import kotlin.jvm.JvmName
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

// What an endpoint answers: one case, or one case for each subclass of a sealed type.

class CaseDoc(val status: Status, val docs: List<Doc>, val description: String? = null)

class UnexpectedStatus(val status: Status) : Exception("The response has the undeclared status $status${status.reason?.let { " ($it)" } ?: ""}")

internal fun Doc.readLimit(request: Boolean): Long = limit ?: if (request) Body.DEFAULT_LIMIT else Long.MAX_VALUE

internal fun tooLarge(limit: Long): Problem =
    Problem(In.Body, "body", false, "is larger than $limit bytes, the most that is read of it. A body says another limit with limit(bytes), and a stream has none.", status = Status.ContentTooLarge)

/** The responses that carry an [O]. */
sealed class Output<O> {
    abstract val cases: List<CaseDoc>

    internal abstract fun select(value: O): Case<O>

    /** [accept] is what the request said in its `Accept` headers: a body that can be in more than one format is written in the one asked for. */
    internal open fun encode(value: O, accept: List<String> = []): Response {
        val case = select(value)
        val out = case.part.written(value, accept)
        return Response(case.status, out.headers.build(), out.body)
    }

    /** `null` when [status] is not one of the cases. A body that is read whole is read to its end first. */
    internal abstract fun decoder(status: Status): (suspend (Response) -> O)?

    /** The value that answers a request that cannot be read, when [malformed] said which. */
    internal open val unreadable: ((List<Problem>) -> O)? get() = null

    /** Whether the declared cases also answer unreadable requests. */
    val handlesMalformed: Boolean get() = unreadable != null

    internal fun malformedResponse(problems: List<Problem>, accept: List<String>): Response? =
        unreadable?.let { encode(it(problems), accept) }

    internal val statuses: Set<Status> get() = cases.mapTo(LinkedHashSet()) { it.status }

    internal suspend fun decode(response: Response): O {
        val decode = decoder(response.status)
        if (decode == null) {
            // Nobody reads the body of a status that was not declared, so the engine has its connection back here.
            response.body.discard()
            throw UnexpectedStatus(response.status)
        }
        return decode(response)
    }
}

/** One response: a status, and the part that carries the value. Alone it is the whole [Output]. */
open class Case<A> internal constructor(val status: Status, internal val part: Part<A, Anywhere>, internal val description: String? = null) : Output<A>() {
    init {
        part.docs.requireDistinct("The response $status")
        // An engine drops the body of such a response, and a client then reads the real one as `body: missing`.
        // 205 is here too: a server must not send content with it (RFC 9110, 15.3.6).
        require((!status.bodiless && status != Status.ResetContent) || part.docs.none { it.location == In.Body }) {
            "The response $status has no body (RFC 9110, 6.4.1), so it cannot carry one: case($status) and headers, or another status."
        }
    }

    override val cases: List<CaseDoc> get() = [CaseDoc(status, part.docs, description)]

    open fun description(text: String): Case<A> = Case(status, part, text)

    // A client reads all of a body that is read whole. Only the body itself can say that this is too much.
    private val whole: Long? = part.docs.firstOrNull { it.location == In.Body && !it.streamed }?.readLimit(request = false)

    private val bodiless: Boolean = part.docs.none { it.location == In.Body }

    override fun select(value: A): Case<A> = this

    override fun decoder(status: Status): (suspend (Response) -> A)? = if (status != this.status) null else { response ->
        val body = try {
            if (whole == null) response.body else response.body.whole(whole)
        } catch (e: TooLarge) {
            throw Rejected([tooLarge(e.limit)])
        }
        // A case without a body does not read one that came all the same.
        if (bodiless) body.discard()
        try {
            part.read(Incoming(emptyMap(), QueryParameters.Empty, response.headers, body))
        } catch (e: Throwable) {
            // A response that is refused by its headers hands its stream to nobody, so it is given back here, cancelled or not.
            withContext(NonCancellable) { body.discard() }
            throw e
        }
    }
}

/** A response with this status and this part: `case(Status.NotFound, json())`. */
fun <A> case(status: Status, part: Part<A, Anywhere>): Case<A> = Case(status, part)

/** A response that is only its status: `case(Status.Unauthorized)`. */
inline fun <reified S : Status> case(status: S): StatusCase<S> {
    require(S::class != Status::class && S::class == status::class) {
        "Use the exact status object type, or case(status, fixed(value)) for a numeric code."
    }
    return StatusCase(status)
}

/** A status-only response. Descriptions preserve its exact type and absence of wire fields. */
class StatusCase<S : Status> @PublishedApi internal constructor(
    private val declared: S,
    description: String? = null,
) : Case<S>(declared, fixed(declared), description) {
    override fun description(text: String): StatusCase<S> = StatusCase(declared, text)
}

/** A response value with no wire fields. Writing a different value is an error. */
fun <A : Any> fixed(value: A): Part<A, Anywhere> = PartOf([], { value }, { actual, _ ->
    // Status equality compares codes; an exact status codec promises the declared instance.
    require(if (value is Status) actual === value else actual == value) {
        "A fixed response can only write the declared value."
    }
})

fun <A> ok(part: Part<A, Anywhere>): Case<A> = case(Status.Ok, part)

fun <A> created(part: Part<A, Anywhere>): Case<A> = case(Status.Created, part)

// A status is a [Status], so a number is refused by the compiler. These say what to write instead.

internal const val A_STATUS = "A status is a Status: `Status.NotFound`, or `Status(299)` for one without a name."

@Deprecated(A_STATUS, level = DeprecationLevel.ERROR)
@JvmName("caseOfCode")
fun <A> case(status: Int, part: Part<A, Anywhere>): Case<A> = throw UnsupportedOperationException()

@Deprecated(A_STATUS, level = DeprecationLevel.ERROR)
@JvmName("caseOfCode")
fun case(status: Int): Case<Unit> = throw UnsupportedOperationException()

// The three below are never called: a part of a request in a response resolves to them, and their message is what the compiler then says.

private const val NOT_IN_A_RESPONSE = "A response cannot carry a query parameter or a capture of the path. Use a header or a body."

@Deprecated(NOT_IN_A_RESPONSE, level = DeprecationLevel.ERROR)
@JvmName("caseOfRequestPart")
fun <A> case(status: Status, part: Part<A, InRequest>): Case<A> = throw UnsupportedOperationException()

@Deprecated(NOT_IN_A_RESPONSE, level = DeprecationLevel.ERROR)
@JvmName("okOfRequestPart")
fun <A> ok(part: Part<A, InRequest>): Case<A> = throw UnsupportedOperationException()

@Deprecated(NOT_IN_A_RESPONSE, level = DeprecationLevel.ERROR)
@JvmName("createdOfRequestPart")
fun <A> created(part: Part<A, InRequest>): Case<A> = throw UnsupportedOperationException()

/** The same response, carrying another type. */
fun <A, B> Case<A>.transform(to: (A) -> B, from: (B) -> A): Case<B> = Case(status, part.transform(to, from), description)

@Deprecated("A response is read and written, so $BOTH_DIRECTIONS", level = DeprecationLevel.ERROR)
fun <A, B> Case<A>.map(to: (A) -> B): Case<B> = throw UnsupportedOperationException()

private class Answering<O>(val all: Output<O>, override val unreadable: (List<Problem>) -> O) : Output<O>() {
    override val cases: List<CaseDoc> get() = all.cases
    override fun select(value: O): Case<O> = all.select(value)
    override fun decoder(status: Status): (suspend (Response) -> O)? = all.decoder(status)
}

/**
 * These errors, and which of them answers a request that cannot be read: a header that is missing, a body that is not JSON.
 * It is said once, with the errors, and holds for every endpoint that has them:
 * `Cases.ApiError(…).malformed { problems -> Invalid(problems.map { it.message }) }`.
 * Without it such a request is answered with a 400 that carries the problems as text.
 */
fun <E> Output<E>.malformed(error: (List<Problem>) -> E): Output<E> = Answering(this, error)

private class OneOf<O>(val all: List<Case<out O>>, val index: (O) -> Int) : Output<O>() {
    init {
        val twice = all.groupBy { it.status }.filterValues { it.size > 1 }.keys
        check(twice.isEmpty()) { "The statuses $twice are declared more than once, so a response with one of them cannot be told apart." }
    }

    override val cases: List<CaseDoc> get() = all.flatMap { it.cases }

    @Suppress("UNCHECKED_CAST")
    override fun select(value: O): Case<O> = all[index(value)] as Case<O>

    override fun decoder(status: Status): (suspend (Response) -> O)? = all.firstNotNullOfOrNull { it.decoder(status) }
}

/** A sum: its cases, and which of them a value is. The generator writes the `when` that answers that. */
@GeneratedApi
fun <O> oneOf(cases: List<Case<out O>>, index: (O) -> Int): Output<O> = OneOf(cases, index)

/** The case of an object: the status alone stands for [value]. */
@GeneratedApi
fun <S : Any> only(case: StatusCase<*>, value: S): Case<S> = Case(case.status, fixed(value), case.description)

/** The errors of an endpoint that cannot fail. */
internal object Never : Output<Nothing>() {
    override val cases: List<CaseDoc> get() = []
    override fun select(value: Nothing): Case<Nothing> = value
    override fun decoder(status: Status): (suspend (Response) -> Nothing)? = null
}
