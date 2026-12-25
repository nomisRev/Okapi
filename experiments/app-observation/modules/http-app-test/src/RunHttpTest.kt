package observation

import http.*
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest

fun runHttpTest(route: Route, check: Check): TestResult = runTest { route.test(check) }

fun runHttpTest(routes: Routes, check: Check): TestResult = runTest { routes.test(check) }
