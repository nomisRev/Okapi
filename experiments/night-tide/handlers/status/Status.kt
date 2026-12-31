package http

@RequiresOptIn("Declare a custom status deliberately. Only an object represents one typed error.")
@Retention(AnnotationRetention.BINARY)
annotation class CustomStatusCode

/** Status identity on the wire is numeric. A declared object also gives an error its own Kotlin type. */
@OptIn(CustomStatusCode::class)
@SubclassOptInRequired(CustomStatusCode::class)
open class Status protected constructor(val code: Int, val reason: String? = null) {
    init {
        require(valid(code)) { "$code is outside the HTTP status range 100..599." }
        // Keep the text portable across HTTP/1 encoders. An empty phrase is allowed.
        require(reason == null || reason.all { it == '\t' || it in ' '..'~' }) {
            "A reason phrase can contain printable ASCII and horizontal tabs only."
        }
    }

    final override fun equals(other: Any?) = other is Status && code == other.code
    final override fun hashCode() = code
    final override fun toString() = code.toString()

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

    private class Other(code: Int, phrase: String? = null) : Status(code, phrase)

    companion object {
        fun valid(code: Int): Boolean = code in 100..599

        operator fun invoke(code: Int, reason: String): Status = Other(code, reason)

        operator fun invoke(code: Int): Status {
            require(valid(code)) { "$code is outside the HTTP status range 100..599." }
            return Codes.byNumber[code - 100]
        }
    }

    // Initialise on first numeric lookup. Only numbers, never user-supplied phrases, are interned.
    private object Codes {
        val byNumber = Array<Status>(500) { offset -> lookup(offset + 100) }

        private fun lookup(code: Int): Status = when (code) {
            100 -> Continue
            101 -> SwitchingProtocols
            102 -> Processing
            103 -> EarlyHints
            104 -> UploadResumptionSupported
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
            305 -> UseProxy
            306 -> Unused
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
            418 -> ImATeapot
            421 -> MisdirectedRequest
            422 -> UnprocessableContent
            423 -> Locked
            424 -> FailedDependency
            425 -> TooEarly
            426 -> UpgradeRequired
            428 -> PreconditionRequired
            429 -> TooManyRequests
            431 -> RequestHeaderFieldsTooLarge
            444 -> NoResponse
            451 -> UnavailableForLegalReasons
            494 -> RequestHeaderTooLarge
            495 -> SslCertificateError
            496 -> SslCertificateRequired
            497 -> HttpRequestSentToHttpsPort
            499 -> ClientClosedRequest
            500 -> InternalServerError
            501 -> NotImplemented
            502 -> BadGateway
            503 -> ServiceUnavailable
            504 -> GatewayTimeout
            505 -> HttpVersionNotSupported
            506 -> VariantAlsoNegotiates
            507 -> InsufficientStorage
            508 -> LoopDetected
            510 -> NotExtended
            511 -> NetworkAuthenticationRequired
            520 -> WebServerReturnedUnknownError
            521 -> WebServerIsDown
            522 -> ConnectionTimedOut
            523 -> OriginIsUnreachable
            524 -> TimeoutOccurred
            525 -> SslHandshakeFailed
            526 -> InvalidSslCertificate
            530 -> CloudflareError
            else -> Other(code)
        }
    }

    // 1xx
    object Continue : Status(100, "Continue")
    object SwitchingProtocols : Status(101, "Switching Protocols")
    object Processing : Status(102, "Processing")
    object EarlyHints : Status(103, "Early Hints")
    /** Temporary IANA registration through 2027-11-13. */
    object UploadResumptionSupported : Status(104, "Upload Resumption Supported")

    // 2xx
    object Ok : Status(200, "OK")
    object Created : Status(201, "Created")
    object Accepted : Status(202, "Accepted")
    object NonAuthoritativeInformation : Status(203, "Non-Authoritative Information")
    object NoContent : Status(204, "No Content")
    object ResetContent : Status(205, "Reset Content")
    object PartialContent : Status(206, "Partial Content")
    object MultiStatus : Status(207, "Multi-Status")
    object AlreadyReported : Status(208, "Already Reported")
    object ImUsed : Status(226, "IM Used")

    // 3xx
    object MultipleChoices : Status(300, "Multiple Choices")
    object MovedPermanently : Status(301, "Moved Permanently")
    object Found : Status(302, "Found")
    object SeeOther : Status(303, "See Other")
    object NotModified : Status(304, "Not Modified")
    /** Deprecated by RFC 9110. */
    object UseProxy : Status(305, "Use Proxy")
    /** Reserved. No semantics are defined. */
    object Unused : Status(306, "Unused")
    object TemporaryRedirect : Status(307, "Temporary Redirect")
    object PermanentRedirect : Status(308, "Permanent Redirect")

    // 4xx
    object BadRequest : Status(400, "Bad Request")
    object Unauthorized : Status(401, "Unauthorized")
    object PaymentRequired : Status(402, "Payment Required")
    object Forbidden : Status(403, "Forbidden")
    object NotFound : Status(404, "Not Found")
    object MethodNotAllowed : Status(405, "Method Not Allowed")
    object NotAcceptable : Status(406, "Not Acceptable")
    object ProxyAuthenticationRequired : Status(407, "Proxy Authentication Required")
    object RequestTimeout : Status(408, "Request Timeout")
    object Conflict : Status(409, "Conflict")
    object Gone : Status(410, "Gone")
    object LengthRequired : Status(411, "Length Required")
    object PreconditionFailed : Status(412, "Precondition Failed")
    object ContentTooLarge : Status(413, "Content Too Large")
    object UriTooLong : Status(414, "URI Too Long")
    object UnsupportedMediaType : Status(415, "Unsupported Media Type")
    object RangeNotSatisfiable : Status(416, "Range Not Satisfiable")
    object ExpectationFailed : Status(417, "Expectation Failed")
    /** Reserved in HTTP. Conventional name from RFC 2324. */
    object ImATeapot : Status(418, "I'm a teapot")
    object MisdirectedRequest : Status(421, "Misdirected Request")
    object UnprocessableContent : Status(422, "Unprocessable Content")
    object Locked : Status(423, "Locked")
    object FailedDependency : Status(424, "Failed Dependency")
    object TooEarly : Status(425, "Too Early")
    object UpgradeRequired : Status(426, "Upgrade Required")
    object PreconditionRequired : Status(428, "Precondition Required")
    object TooManyRequests : Status(429, "Too Many Requests")
    object RequestHeaderFieldsTooLarge : Status(431, "Request Header Fields Too Large")
    object UnavailableForLegalReasons : Status(451, "Unavailable For Legal Reasons")

    // 5xx
    object InternalServerError : Status(500, "Internal Server Error")
    object NotImplemented : Status(501, "Not Implemented")
    object BadGateway : Status(502, "Bad Gateway")
    object ServiceUnavailable : Status(503, "Service Unavailable")
    object GatewayTimeout : Status(504, "Gateway Timeout")
    object HttpVersionNotSupported : Status(505, "HTTP Version Not Supported")
    object VariantAlsoNegotiates : Status(506, "Variant Also Negotiates")
    object InsufficientStorage : Status(507, "Insufficient Storage")
    object LoopDetected : Status(508, "Loop Detected")
    /** Obsolete extension from RFC 2774. */
    object NotExtended : Status(510, "Not Extended")
    object NetworkAuthenticationRequired : Status(511, "Network Authentication Required")

    // nginx conventions. These codes are outside the IANA registry.
    object NoResponse : Status(444, "No Response")
    object RequestHeaderTooLarge : Status(494, "Request Header Too Large")
    object SslCertificateError : Status(495, "SSL Certificate Error")
    object SslCertificateRequired : Status(496, "SSL Certificate Required")
    object HttpRequestSentToHttpsPort : Status(497, "HTTP Request Sent to HTTPS Port")
    object ClientClosedRequest : Status(499, "Client Closed Request")

    // Cloudflare conventions. These codes are outside the IANA registry.
    object WebServerReturnedUnknownError : Status(520, "Web Server Returned an Unknown Error")
    object WebServerIsDown : Status(521, "Web Server Is Down")
    object ConnectionTimedOut : Status(522, "Connection Timed Out")
    object OriginIsUnreachable : Status(523, "Origin Is Unreachable")
    object TimeoutOccurred : Status(524, "A Timeout Occurred")
    object SslHandshakeFailed : Status(525, "SSL Handshake Failed")
    object InvalidSslCertificate : Status(526, "Invalid SSL Certificate")
    object CloudflareError : Status(530, "Cloudflare Error")
}
