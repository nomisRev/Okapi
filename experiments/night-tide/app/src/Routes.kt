package observation

import http.*
import kotlin.jvm.JvmInline

@JvmInline
value class Routes private constructor(private val values: List<Route>) {
    companion object {
        operator fun of(vararg routes: Route): Routes = Routes(routes.toList())
    }

    fun handler(): HttpHandler = routes(values)

    fun around(middleware: (Operation) -> Middleware) = Routes(values.around(middleware))

    operator fun plus(other: Routes): Routes = Routes(values + other.values)
}
