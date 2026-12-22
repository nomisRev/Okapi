package example

import arrow.continuations.SuspendApp
import arrow.core.raise.Raise
import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resourceScope
import http.Authentication
import http.Endpoint
import http.HttpClient
import http.Method.POST
import http.Middleware
import http.Path
import http.Port
import http.Route
import http.around
import http.div
import http.invoke
import http.json
import http.netty.nettyServer
import http.ok
import http.routes
import http.server
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.SigningKey
import io.opentelemetry.api.trace.Tracer
import io.opentelemetry.sdk.common.CompletableResultCode
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import io.opentelemetry.sdk.trace.export.SpanExporter
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

// ───────────────────────── The edge: what a module of ours would hold ─────────────────────────

/**
 * A server as a program. [block] makes what the program is made of, in order: each thing is a resource of the scope, so it is
 * released when the program ends, the last one first. When [block] returns, the program goes on until it is told to stop:
 * SIGTERM or SIGINT, after which the resources have [timeout] to be released.
 */
fun serverApp(timeout: Duration = Duration.INFINITE, block: suspend ResourceScope.() -> Unit): Unit =
    SuspendApp(timeout = timeout) {
        resourceScope {
            block()
            awaitCancellation()
        }
    }

// ───────────────────────── The application ─────────────────────────

class Config(val port: Port, val drain: Duration) {
    companion object {
        fun fromEnvironment() = Config(Port(System.getenv("PORT")?.toInt() ?: 8080), drain = 1.seconds)
    }
}

val loud = Endpoint(POST, "users" / Path.int("id") / "shout", ok(json<User>()), apiError)

// What the application does is a function with its needs in the context, and its body reads as calls.
context(_: HttpClient, _: Raise<ApiError>)
suspend fun shout(id: Int): User {
    val user = UserApi.get(id)
    return UserApi.rename(id to NewUser(user.name.uppercase()))
}

// Routes say what they need in the same way: the client of the users' API, and a tracer.
context(_: HttpClient, _: Tracer)
fun gateway(): List<Route> = listOf(
    loud.server { id -> span("shout") { shout(id) } },
    // A secured call: the credential is the one that the client was given for `bearer`.
    UserApi.delete.server(Authentication(bearer) { token -> token }) { _, id -> UserApi.delete(id) },
)

// A resource of the application is a function with `ResourceScope` in its context. It is called like any other function.
context(scope: ResourceScope)
suspend fun telemetry(): SdkTracerProvider =
    scope.install({ SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(Printed)).build() }) { provider, _ ->
        provider.close()
        println("5. telemetry is closed, after the last span")
    }

fun main() = serverApp {
    val config = Config.fromEnvironment()

    // Made in this order, released in the reverse order.
    val tracer = telemetry().get("example")
    val users = usersApi().with(tracer.client()).with(bearer) { "s3cret" }
    onRelease { println("4. the clients are closed") }

    // Values up to here, contexts from here: the one place where the application is given what it needs.
    val app = context(users, tracer) {
        routes(gateway().around(tracer.server()) + health.server { "up" })
    }
    val server = nettyServer(app, config.port)
    onRelease { println("3. the server has stopped: no request is running") }
    // The last one made is the first to go: the program is told to stop, and still serves while the load balancer learns of it.
    onRelease {
        println("1. told to stop: not ready any more")
        delay(config.drain)
        println("2. drained for ${config.drain}")
    }
    println("listening on ${server.port}")
}

// ───────────────────────── For the demo ─────────────────────────

/** The users' API of `example/src/Server.kt`, in memory, which prints the `traceparent` that it is called with. */
suspend fun usersApi(): HttpClient {
    val issuer = Issuer(SigningKey.generate(Algorithm.ES256, kid = "2026-12"))
    val said: Middleware = { next ->
        { request ->
            println("   users' API: ${request.method} /${request.path.joinToString("/")} traceparent=${request.headers["traceparent"]}")
            next(request)
        }
    }
    return HttpClient(app(HttpClient(issuer.http))).with(said)
}

private object Printed : SpanExporter {
    override fun export(spans: Collection<SpanData>): CompletableResultCode {
        for (span in spans) println("   span ${span.kind} '${span.name}' trace=${span.traceId.takeLast(6)} id=${span.spanId.takeLast(4)} parent=${span.parentSpanId.takeLast(4)}")
        return CompletableResultCode.ofSuccess()
    }

    override fun flush(): CompletableResultCode = CompletableResultCode.ofSuccess()

    override fun shutdown(): CompletableResultCode = CompletableResultCode.ofSuccess()
}
