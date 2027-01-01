package http

/**
 * The names of well-known header fields, as `String`s: `headers[HeaderName.ContentType]`, `HeaderName.Vary to "Origin"`.
 * A name is written as its standard spells it, and [Headers] compares it without case (RFC 9110, 5.1).
 *
 * Why the names are `String`s and not a type. A `HeaderName` would have to compare without case, so `HeaderName("vary")` equals
 * `HeaderName("Vary")`. A value class can do that only with a custom `equals` (`-XXLanguage:+CustomEqualsInValueClasses`), and
 * with Kotlin 2.5.0 (and 2.5.20-dev-9017) the native backend ignores that `equals` when both sides are unboxed: `a == b` and
 * `when (b) { a -> … }` compare the `String`s, case and all, while `setOf(a)`, `listOf(a)` and `(a as Any) == b`, which box,
 * ignore case. On the JVM and Wasm all of them ignore case. An answer that depends on boxing is worse than no type, so there is
 * no value class. With `FullValueClasses` on as well, Wasm and native get every comparison wrong, and the nightly refuses the
 * combination. Measured on 2026-12-19: tools/review/design/3-headers.md, "Measured: a `HeaderName` with case-insensitive equality is not
 * usable", with a reproducer in tools/review/upstream-issues/kotlin/1-custom-equals-ignored-on-native/. The feature request is KT-24874.
 *
 * The two ways around it were turned down: lowercasing a name when it is made changes what HTTP/1.1 sends, and an ordinary class
 * with its own `equals` allocates for every name. Measure again with a new compiler, and make this a value class when the native
 * backend honours its `equals`.
 */
object HeaderName {
    const val Accept: String = "Accept"
    const val Allow: String = "Allow"
    const val Authorization: String = "Authorization"
    const val Connection: String = "Connection"
    const val ContentLength: String = "Content-Length"
    const val ContentType: String = "Content-Type"
    const val Host: String = "Host"
    const val Origin: String = "Origin"
    const val TransferEncoding: String = "Transfer-Encoding"
    const val Vary: String = "Vary"
    const val WwwAuthenticate: String = "WWW-Authenticate"
    const val XContentTypeOptions: String = "X-Content-Type-Options"
    const val XFrameOptions: String = "X-Frame-Options"
    const val StrictTransportSecurity: String = "Strict-Transport-Security"
    const val ContentSecurityPolicy: String = "Content-Security-Policy"

    // Where a browser's request comes from (Fetch Metadata Request Headers, W3C, 2.3).
    const val SecFetchSite: String = "Sec-Fetch-Site"

    // The CORS protocol (Fetch standard, 3.3.2 to 3.3.4).
    const val AccessControlAllowCredentials: String = "Access-Control-Allow-Credentials"
    const val AccessControlAllowHeaders: String = "Access-Control-Allow-Headers"
    const val AccessControlAllowMethods: String = "Access-Control-Allow-Methods"
    const val AccessControlAllowOrigin: String = "Access-Control-Allow-Origin"
    const val AccessControlExposeHeaders: String = "Access-Control-Expose-Headers"
    const val AccessControlMaxAge: String = "Access-Control-Max-Age"
    const val AccessControlRequestHeaders: String = "Access-Control-Request-Headers"
    const val AccessControlRequestMethod: String = "Access-Control-Request-Method"
}
