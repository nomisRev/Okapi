package http

import http.Method.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MethodTest {
    @Test
    fun `a method is any token and its case counts`() {
        assertTrue(Method.valid("PURGE"))
        assertTrue(Method.valid("M-SEARCH"))
        assertFalse(Method.valid(""))
        assertFalse(Method.valid("GE T"))
        assertFalse(Method.valid("B@EW"))
        assertFailsWith<IllegalArgumentException> { Method("GE T") }
        assertEquals(GET, Method("GET"))
        assertTrue(Method("get") != GET)
    }

    @Test
    fun `a method is safe or idempotent as RFC 9110 says`() {
        assertEquals(listOf(GET, HEAD, OPTIONS, TRACE, QUERY), all.filter { it.safe })
        assertEquals(listOf(GET, HEAD, PUT, DELETE, OPTIONS, TRACE, QUERY), all.filter { it.idempotent })
        assertFalse(Method("PURGE").idempotent)
    }

    @Test
    fun `a when over the methods names them bare and needs an else`() {
        fun reads(method: Method): Boolean = when (method) {
            GET, HEAD, QUERY -> true
            else -> false
        }
        assertEquals(listOf(GET, HEAD, QUERY), all.filter(::reads))
        assertEquals("QUERY", QUERY.toString())
    }

    private val all = listOf(GET, HEAD, POST, PUT, DELETE, CONNECT, OPTIONS, TRACE, PATCH, QUERY)
}
