package observation

import http.*

typealias Check = suspend context(HttpClient) () -> Unit

suspend fun Routes.test(check: Check) = HttpClient(routes(values)).test(check)

suspend fun Route.test(check: Check) = HttpClient(routes(this)).test(check)
