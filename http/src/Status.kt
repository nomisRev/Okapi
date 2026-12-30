package http

import kotlin.jvm.JvmInline

/** Opt in when declaring a custom status type. HTTP contracts remain ordinary values. */
@RequiresOptIn("Declare a custom status deliberately. Use an object for an exact response type.")
@Retention(AnnotationRetention.BINARY)
annotation class CustomStatusCode

/**
 * The status of a response: `Status.Ok`, `Status.NotFound`, or `Status(299)` for one that has no name here.
 *
 * Named objects have their own Kotlin types. Equality and hashing compare the numeric wire code.
 *
 * The statuses are not a closed set. HTTP lets a server answer with any number from 100 to 599 (RFC 9110, 15),
 * and a client that does not know it reads it as the class it is in: a 299 is a success. So a `when` over the statuses
 * needs an `else`, and a `when` over their [kind] does not: that set is closed.
 */
@OptIn(CustomStatusCode::class)
@SubclassOptInRequired(CustomStatusCode::class)
open class Status protected constructor(val code: Int) {
    init {
        require(valid(code)) { "$code is not an HTTP status: a status is a number from 100 to 599." }
    }

    /** What the first digit says: the one thing that every client knows of a status. */
    enum class Kind { Informational, Successful, Redirection, ClientError, ServerError }

    val kind: Kind
        get() = when (code / 100) {
            1 -> Kind.Informational
            2 -> Kind.Successful
            3 -> Kind.Redirection
            4 -> Kind.ClientError
            else -> Kind.ServerError
        }

    /** A response of this status has no body, whatever its headers say (RFC 9110, 6.4.1): 1xx, 204 and 304. */
    val bodiless: Boolean get() = kind == Kind.Informational || code == 204 || code == 304

    /** The phrase that the registry of IANA gives this status: `Not Found`. `null` for a status that it does not name. */
    val reason: String?
        get() = when (code) {
            100 -> "Continue"
            101 -> "Switching Protocols"
            102 -> "Processing"
            103 -> "Early Hints"
            200 -> "OK"
            201 -> "Created"
            202 -> "Accepted"
            203 -> "Non-Authoritative Information"
            204 -> "No Content"
            205 -> "Reset Content"
            206 -> "Partial Content"
            207 -> "Multi-Status"
            208 -> "Already Reported"
            226 -> "IM Used"
            300 -> "Multiple Choices"
            301 -> "Moved Permanently"
            302 -> "Found"
            303 -> "See Other"
            304 -> "Not Modified"
            305 -> "Use Proxy"
            307 -> "Temporary Redirect"
            308 -> "Permanent Redirect"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            402 -> "Payment Required"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            406 -> "Not Acceptable"
            407 -> "Proxy Authentication Required"
            408 -> "Request Timeout"
            409 -> "Conflict"
            410 -> "Gone"
            411 -> "Length Required"
            412 -> "Precondition Failed"
            413 -> "Content Too Large"
            414 -> "URI Too Long"
            415 -> "Unsupported Media Type"
            416 -> "Range Not Satisfiable"
            417 -> "Expectation Failed"
            421 -> "Misdirected Request"
            422 -> "Unprocessable Content"
            423 -> "Locked"
            424 -> "Failed Dependency"
            425 -> "Too Early"
            426 -> "Upgrade Required"
            428 -> "Precondition Required"
            429 -> "Too Many Requests"
            431 -> "Request Header Fields Too Large"
            451 -> "Unavailable For Legal Reasons"
            500 -> "Internal Server Error"
            501 -> "Not Implemented"
            502 -> "Bad Gateway"
            503 -> "Service Unavailable"
            504 -> "Gateway Timeout"
            505 -> "HTTP Version Not Supported"
            506 -> "Variant Also Negotiates"
            507 -> "Insufficient Storage"
            508 -> "Loop Detected"
            510 -> "Not Extended"
            511 -> "Network Authentication Required"
            else -> null
        }

    /** The number, as it is on the wire and in a log: `404`. The [reason] is not in it, so a text that held a number holds the same. */
    final override fun toString(): String = code.toString()
    final override fun equals(other: Any?): Boolean = other is Status && code == other.code
    final override fun hashCode(): Int = code

    /** The statuses that the registry of IANA names, by the names of RFC 9110 where it has them. */
    companion object {
        /**
         * Whether [code] is a status. An engine asks this of the number that came over the wire before it makes a [Status] of it,
         * so that a number that is not one is a response that cannot be read, and not an [IllegalArgumentException].
         */
        fun valid(code: Int): Boolean = code in 100..599

        /** A canonical numeric status. A custom singleton is recovered by its endpoint codec. */
        operator fun invoke(code: Int): Status {
            require(valid(code)) { "$code is not an HTTP status: a status is a number from 100 to 599." }
            return Codes.byNumber[code - 100]
        }
    }

    private class Other(code: Int) : Status(code)

    private object Codes {
        val byNumber: Array<Status> = Array(500) { offset ->
            val code = offset + 100
            when (code) {
                100 -> Continue
                101 -> SwitchingProtocols
                102 -> Processing
                103 -> EarlyHints
                200 -> Ok
                201 -> Created
                202 -> Accepted
                203 -> NonAuthoritativeInformation
                204 -> NoContent
                205 -> ResetContent
                206 -> PartialContent
                207 -> MultiStatus
                208 -> AlreadyReported
                226 -> ImUsed
                300 -> MultipleChoices
                301 -> MovedPermanently
                302 -> Found
                303 -> SeeOther
                304 -> NotModified
                307 -> TemporaryRedirect
                308 -> PermanentRedirect
                400 -> BadRequest
                401 -> Unauthorized
                402 -> PaymentRequired
                403 -> Forbidden
                404 -> NotFound
                405 -> MethodNotAllowed
                406 -> NotAcceptable
                407 -> ProxyAuthenticationRequired
                408 -> RequestTimeout
                409 -> Conflict
                410 -> Gone
                411 -> LengthRequired
                412 -> PreconditionFailed
                413 -> ContentTooLarge
                414 -> UriTooLong
                415 -> UnsupportedMediaType
                416 -> RangeNotSatisfiable
                417 -> ExpectationFailed
                421 -> MisdirectedRequest
                422 -> UnprocessableContent
                423 -> Locked
                424 -> FailedDependency
                425 -> TooEarly
                426 -> UpgradeRequired
                428 -> PreconditionRequired
                429 -> TooManyRequests
                431 -> RequestHeaderFieldsTooLarge
                451 -> UnavailableForLegalReasons
                500 -> InternalServerError
                501 -> NotImplemented
                502 -> BadGateway
                503 -> ServiceUnavailable
                504 -> GatewayTimeout
                505 -> HttpVersionNotSupported
                506 -> VariantAlsoNegotiates
                507 -> InsufficientStorage
                508 -> LoopDetected
                511 -> NetworkAuthenticationRequired
                else -> Other(code)
            }
        }
    }

    // 1xx
    object Continue : Status(100)
    object SwitchingProtocols : Status(101)
    object Processing : Status(102)
    object EarlyHints : Status(103)

    // 2xx
    object Ok : Status(200)
    object Created : Status(201)
    object Accepted : Status(202)
    object NonAuthoritativeInformation : Status(203)
    object NoContent : Status(204)
    object ResetContent : Status(205)
    object PartialContent : Status(206)
    object MultiStatus : Status(207)
    object AlreadyReported : Status(208)
    object ImUsed : Status(226)

    // 3xx
    object MultipleChoices : Status(300)
    object MovedPermanently : Status(301)
    object Found : Status(302)
    object SeeOther : Status(303)
    object NotModified : Status(304)
    object TemporaryRedirect : Status(307)
    object PermanentRedirect : Status(308)

    // 4xx
    object BadRequest : Status(400)
    object Unauthorized : Status(401)
    object PaymentRequired : Status(402)
    object Forbidden : Status(403)
    object NotFound : Status(404)
    object MethodNotAllowed : Status(405)
    object NotAcceptable : Status(406)
    object ProxyAuthenticationRequired : Status(407)
    object RequestTimeout : Status(408)
    object Conflict : Status(409)
    object Gone : Status(410)
    object LengthRequired : Status(411)
    object PreconditionFailed : Status(412)
    object ContentTooLarge : Status(413)
    object UriTooLong : Status(414)
    object UnsupportedMediaType : Status(415)
    object RangeNotSatisfiable : Status(416)
    object ExpectationFailed : Status(417)
    object MisdirectedRequest : Status(421)
    object UnprocessableContent : Status(422)
    object Locked : Status(423)
    object FailedDependency : Status(424)
    object TooEarly : Status(425)
    object UpgradeRequired : Status(426)
    object PreconditionRequired : Status(428)
    object TooManyRequests : Status(429)
    object RequestHeaderFieldsTooLarge : Status(431)
    object UnavailableForLegalReasons : Status(451)

    // 5xx
    object InternalServerError : Status(500)
    object NotImplemented : Status(501)
    object BadGateway : Status(502)
    object ServiceUnavailable : Status(503)
    object GatewayTimeout : Status(504)
    object HttpVersionNotSupported : Status(505)
    object VariantAlsoNegotiates : Status(506)
    object InsufficientStorage : Status(507)
    object LoopDetected : Status(508)
    object NetworkAuthenticationRequired : Status(511)
}

/**
 * The scheme of an [Origin]. These two are the ones that an engine of this library speaks:
 * open an issue if you need another one.
 */
enum class Scheme(val text: String, val defaultPort: Port) {
    Http("http", Port(80)),
    Https("https", Port(443));

    /** A request of this scheme goes over TLS. */
    val secure: Boolean get() = this == Https

    override fun toString(): String = text

    companion object {
        /** The scheme that [text] names, in any case: `http`, `HTTPS`. `null` for one that is not [Http] or [Https]. */
        fun of(text: String): Scheme? = when {
            text.equals("http", ignoreCase = true) -> Http
            text.equals("https", ignoreCase = true) -> Https
            else -> null
        }
    }
}

/** A port of TCP: a number from 1 to 65535. It is an `Int` at run time. */
@JvmInline
value class Port(val number: Int) {
    init {
        require(valid(number)) { "$number is not a port: a port is a number from 1 to 65535." }
    }

    override fun toString(): String = number.toString()

    companion object {
        /** Whether [number] is a port: what to ask of a number that is read, before a [Port] is made of it. */
        fun valid(number: Int): Boolean = number in 1..65535
    }
}
