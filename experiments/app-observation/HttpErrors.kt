package observation

import http.Output
import http.Status
import kotlin.reflect.KClass

/** A server interpretation of the declared API cases. The actual HTTP exchange is observed separately. */
fun <E> Output<E>.classifyForServer(): ErrorClassifier<E, Status> =
    ErrorClassifier.from("api.error.status", cases.map { it.status }, { it.code.toString() }, ::statusOf)
        .failWhen { it.kind == Status.Kind.ServerError }

/** Use the case labels for a business operation. Only a declared case can supply a value. */
fun <E> Output<E>.reasons(
    dimension: String = "api.error.reason",
    vararg overrides: Pair<KClass<out E & Any>, String>,
): ErrorClassifier<E, Status> {
    val supplied = overrides.toMap()
    require(supplied.size == overrides.size) { "A variant has two reasons" }
    for (type in supplied.keys) require(cases.any { it.variant == type }) { "No declared case for $type" }
    val labels = cases.associate { case ->
        val label = case.variant?.let { supplied[it] } ?: case.reason ?: case.status.code.toString()
        case.status to label
    }
    return ErrorClassifier.from(dimension, labels.keys.toList(), labels::getValue, ::statusOf)
        .failWhen { it.kind == Status.Kind.ServerError }
}

operator fun <E> Span.Companion.invoke(name: String, error: Output<E>) =
    Span(name, error = error.classifyForServer())

operator fun <I, E> Span.Companion.invoke(name: String, attributes: Attributes<I>, error: Output<E>) =
    Span(name, attributes = attributes, error = error.classifyForServer())

operator fun <E, O> Span.Companion.invoke(name: String, error: Output<E>, result: Attributes<O>) =
    Span(name, error = error.classifyForServer(), result = result)

operator fun <I, E, O> Span.Companion.invoke(
    name: String, attributes: Attributes<I>, error: Output<E>, result: Attributes<O>,
) = Span(name, attributes = attributes, error = error.classifyForServer(), result = result)
