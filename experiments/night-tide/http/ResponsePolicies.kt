package http

import http.cache.CacheControl

/** A route may supply a more specific policy. Never duplicate a field set by the handler. */
private fun defaultHeader(name: String, value: String): Middleware = { next ->
    { request ->
        val response = next(request)
        if (name in response.headers) response
        else response.copy(headers = response.headers + (name to value))
    }
}

fun cacheControl(policy: CacheControl): Middleware = defaultHeader("Cache-Control", policy.toString())

enum class ReferrerPolicy(internal val directive: String) {
    NoReferrer("no-referrer"),
    SameOrigin("same-origin"),
    StrictOriginWhenCrossOrigin("strict-origin-when-cross-origin"),
}

fun referrerPolicy(policy: ReferrerPolicy): Middleware = defaultHeader("Referrer-Policy", policy.directive)
