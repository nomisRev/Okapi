package observation

import http.*
import kotlin.jvm.JvmInline
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest

@JvmInline
value class Routes private constructor(internal val values: List<Route>) {
    companion object {
        operator fun of(vararg routes: Route): Routes = Routes(routes.toList())
    }

    operator fun plus(other: Routes): Routes = Routes(values + other.values)
}

typealias Check = suspend context(HttpClient) () -> Unit

suspend fun Routes.test(check: Check) = context(HttpClient(routes(values))) { check() }

suspend fun Route.test(check: Check) = context(HttpClient(routes(this))) { check() }

fun runHttpTest(route: Route, check: Check): TestResult = runTest { route.test(check) }

fun runHttpTest(routes: Routes, check: Check): TestResult = runTest { routes.test(check) }
