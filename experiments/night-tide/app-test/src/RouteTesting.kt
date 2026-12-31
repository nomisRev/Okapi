package observation

import http.*

suspend fun Routes.test(check: suspend context(HttpClient) () -> Unit) = HttpClient(handler()).test(check)

suspend fun Route.test(check: suspend context(HttpClient) () -> Unit) = HttpClient(routes(this)).test(check)
