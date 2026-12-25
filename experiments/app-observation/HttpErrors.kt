package observation

import http.Output
import http.Status

/** A server interpretation of the declared API cases. The actual HTTP exchange is observed separately. */
fun <E> Output<E>.classifyForServer(): ErrorClassifier<E, Status> =
    ErrorClassifier.from("api.error.status", cases.map { it.status }, { it.code.toString() }, ::statusOf)
        .failWhen { it.kind == Status.Kind.ServerError }
