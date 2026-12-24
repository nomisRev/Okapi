package observation

import http.*
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest

typealias Check = suspend context(HttpClient) () -> Unit

suspend fun Routes.test(check: Check) = context(HttpClient(routes(values))) { check() }

suspend fun Route.test(check: Check) = context(HttpClient(routes(this))) { check() }

fun runHttpTest(route: Route, check: Check): TestResult = runTest { route.test(check) }

fun runHttpTest(routes: Routes, check: Check): TestResult = runTest { routes.test(check) }
