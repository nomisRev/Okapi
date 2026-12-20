package http

import kotlin.jvm.JvmInline

/**
 * The status of a response: `Status.Ok`, `Status.NotFound`, or `Status(299)` for one that has no name here.
 *
 * It is an `Int` at run time: a response holds the number and nothing else, and a comparison is one of numbers.
 *
 * The statuses are not a closed set. HTTP lets a server answer with any number from 100 to 599 (RFC 9110, 15),
 * and a client that does not know it reads it as the class it is in: a 299 is a success. So a `when` over the statuses
 * needs an `else`, and a `when` over their [kind] does not: that set is closed.
 */
@JvmInline
value class Status(val code: Int) {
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
    override fun toString(): String = code.toString()

    /** The statuses that the registry of IANA names, by the names of RFC 9110 where it has them. */
    companion object {
        /**
         * Whether [code] is a status. An engine asks this of the number that came over the wire before it makes a [Status] of it,
         * so that a number that is not one is a response that cannot be read, and not an [IllegalArgumentException].
         */
        fun valid(code: Int): Boolean = code in 100..599

        // 1xx
        val Continue: Status = Status(100)
        val SwitchingProtocols: Status = Status(101)
        val Processing: Status = Status(102)
        val EarlyHints: Status = Status(103)

        // 2xx
        val Ok: Status = Status(200)
        val Created: Status = Status(201)
        val Accepted: Status = Status(202)
        val NonAuthoritativeInformation: Status = Status(203)
        val NoContent: Status = Status(204)
        val ResetContent: Status = Status(205)
        val PartialContent: Status = Status(206)
        val MultiStatus: Status = Status(207)
        val AlreadyReported: Status = Status(208)
        val ImUsed: Status = Status(226)

        // 3xx
        val MultipleChoices: Status = Status(300)
        val MovedPermanently: Status = Status(301)
        val Found: Status = Status(302)
        val SeeOther: Status = Status(303)
        val NotModified: Status = Status(304)
        val TemporaryRedirect: Status = Status(307)
        val PermanentRedirect: Status = Status(308)

        // 4xx
        val BadRequest: Status = Status(400)
        val Unauthorized: Status = Status(401)
        val PaymentRequired: Status = Status(402)
        val Forbidden: Status = Status(403)
        val NotFound: Status = Status(404)
        val MethodNotAllowed: Status = Status(405)
        val NotAcceptable: Status = Status(406)
        val ProxyAuthenticationRequired: Status = Status(407)
        val RequestTimeout: Status = Status(408)
        val Conflict: Status = Status(409)
        val Gone: Status = Status(410)
        val LengthRequired: Status = Status(411)
        val PreconditionFailed: Status = Status(412)
        val ContentTooLarge: Status = Status(413)
        val UriTooLong: Status = Status(414)
        val UnsupportedMediaType: Status = Status(415)
        val RangeNotSatisfiable: Status = Status(416)
        val ExpectationFailed: Status = Status(417)
        val MisdirectedRequest: Status = Status(421)
        val UnprocessableContent: Status = Status(422)
        val Locked: Status = Status(423)
        val FailedDependency: Status = Status(424)
        val TooEarly: Status = Status(425)
        val UpgradeRequired: Status = Status(426)
        val PreconditionRequired: Status = Status(428)
        val TooManyRequests: Status = Status(429)
        val RequestHeaderFieldsTooLarge: Status = Status(431)
        val UnavailableForLegalReasons: Status = Status(451)

        // 5xx
        val InternalServerError: Status = Status(500)
        val NotImplemented: Status = Status(501)
        val BadGateway: Status = Status(502)
        val ServiceUnavailable: Status = Status(503)
        val GatewayTimeout: Status = Status(504)
        val HttpVersionNotSupported: Status = Status(505)
        val VariantAlsoNegotiates: Status = Status(506)
        val InsufficientStorage: Status = Status(507)
        val LoopDetected: Status = Status(508)
        val NetworkAuthenticationRequired: Status = Status(511)
    }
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
