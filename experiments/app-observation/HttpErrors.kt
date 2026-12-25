package observation

import http.Output
import http.Status

/** A server interpretation of the declared API cases. The actual HTTP exchange is observed separately. */
fun <E> Output<E>.classifyForServer(): ErrorClassifier<E, Status> =
    ErrorClassifier.from("api.error.status", cases.map { it.status }, { it.code.toString() }, ::statusOf)
        .failWhen { it.kind == Status.Kind.ServerError }

operator fun <E> Span.Companion.invoke(name: String, error: Output<E>) =
    Span(name, error = error.classifyForServer())

operator fun <I, E> Span.Companion.invoke(name: String, attributes: Attributes<I>, error: Output<E>) =
    Span(name, attributes = attributes, error = error.classifyForServer())

operator fun <E, O> Span.Companion.invoke(name: String, error: Output<E>, result: Attributes<O>) =
    Span(name, error = error.classifyForServer(), result = result)

operator fun <I, E, O> Span.Companion.invoke(
    name: String, attributes: Attributes<I>, error: Output<E>, result: Attributes<O>,
) = Span(name, attributes = attributes, error = error.classifyForServer(), result = result)
