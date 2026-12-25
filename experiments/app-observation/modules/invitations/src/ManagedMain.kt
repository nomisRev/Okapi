package managed

import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resource.context.install
import http.*
import http.app.netty
import http.app.runApplication
import invitations.invitations
import invitations.settings
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import observation.*

context(_: ResourceScope)
internal suspend fun prometheus(): PrometheusMeterRegistry = install({
    PrometheusMeterRegistry(PrometheusConfig.DEFAULT).also { println("opened registry") }
}) { registry, _ ->
    registry.close()
    println("closed registry")
}

// A separate demo launcher explicitly serving the registry on the application's listener.
private val scrape = Endpoint(Method.GET, "metrics", ok(text()))

fun monitored(config: invitations.Settings) = application {
    val registry = prometheus()
    val api = invitations(config)
    serve(metrics = registry.metrics()) {
        api() + [scrape.server { registry.scrape() }]
    }
}

fun main(args: Array<String>) = runApplication(netty(), settings, args, ::monitored)
