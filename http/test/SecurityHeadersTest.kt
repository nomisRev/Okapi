package http

import http.Method.GET
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlinx.coroutines.test.runTest

class SecurityHeadersTest {
    private val handler: HttpHandler = { Response(Status.Ok) }
    private val overTls = Request(GET, listOf("page"), origin = Origin("https://app.example.com"))
    private val plain = Request(GET, listOf("page"), origin = Origin("http://app.example.com"))

    @Test
    fun `a response says how a browser treats it`() = runTest {
        val headers = handler.with(securityHeaders())(overTls).headers
        assertEquals("max-age=31536000; includeSubDomains", headers["Strict-Transport-Security"])
        assertEquals("nosniff", headers["X-Content-Type-Options"])
        assertEquals("DENY", headers["X-Frame-Options"])
        assertEquals("frame-ancestors 'none'", headers["Content-Security-Policy"])
    }

    @Test
    fun `strict transport is said over TLS only or behind a proxy that ends it`() = runTest {
        assertEquals(null, handler.with(securityHeaders())(plain).headers["Strict-Transport-Security"])
        assertEquals("nosniff", handler.with(securityHeaders())(plain).headers["X-Content-Type-Options"])
        assertEquals("max-age=86400", handler.with(securityHeaders(hsts = 1.days, subDomains = false, tlsBefore = true))(plain).headers["Strict-Transport-Security"])
        assertEquals(null, handler.with(securityHeaders(hsts = null))(overTls).headers["Strict-Transport-Security"])
        assertFailsWith<IllegalArgumentException> { securityHeaders(hsts = Duration.INFINITE) }
    }

    @Test
    fun `frames and a policy of ones own`() = runTest {
        val same = handler.with(securityHeaders(frames = Frames.SameOrigin))(overTls).headers
        assertEquals(listOf<String?>("SAMEORIGIN", "frame-ancestors 'self'"), listOf(same["X-Frame-Options"], same["Content-Security-Policy"]))
        val any = handler.with(securityHeaders(frames = Frames.Any))(overTls).headers
        assertEquals(listOf<String?>(null, null), listOf(any["X-Frame-Options"], any["Content-Security-Policy"]))
        val own = handler.with(securityHeaders(contentSecurityPolicy = "default-src 'self'; frame-ancestors 'none'"))(overTls).headers
        assertEquals("default-src 'self'; frame-ancestors 'none'", own["Content-Security-Policy"])
        assertFailsWith<IllegalArgumentException> { securityHeaders(contentSecurityPolicy = "a\nb") }
    }

    @Test
    fun `a header that the handler wrote is left`() = runTest {
        val framed: HttpHandler = { Response(Status.Ok, ["X-Frame-Options" to "SAMEORIGIN", "Content-Security-Policy" to "default-src 'none'"]) }
        val headers = framed.with(securityHeaders())(overTls).headers
        assertEquals(listOf("SAMEORIGIN"), headers.all("X-Frame-Options"))
        assertEquals(listOf("default-src 'none'"), headers.all("Content-Security-Policy"))
        assertEquals("nosniff", headers["X-Content-Type-Options"])
    }
}
