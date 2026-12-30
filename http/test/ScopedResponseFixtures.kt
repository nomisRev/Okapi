package http

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.recover
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable

@Serializable
data class ValidationProblem(val field: String, val message: String)

val scopedBearer = Security.bearer()
val validate = Endpoint.secured(scopedBearer).errors(Status.Unauthorized)
    .post { "documents" / int("id") / "validate" }
    .errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<ValidationProblem>()))
    .returns(Status.NoContent)

val scopedAuthentication = Authentication(scopedBearer, unauthenticated = { Status.Unauthorized }) { token: String ->
    if (token != "Ada") raise(Status.Unauthorized)
    token
}

val scopedApplication = routes(validate.server(scopedAuthentication) { _, id ->
    when (id) {
        0 -> raise(Status.NotFound)
        2 -> raise(flow { emit(ValidationProblem("title", "Required")); emit(ValidationProblem("date", "Invalid")) })
    }
    Status.NoContent
})

// Authentication and NotFound remain required by the caller. Only the streamed error is recovered here.
context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>)
suspend fun validateDocument(http: HttpClient, id: Int, report: suspend (ValidationProblem) -> Unit): Boolean =
    validate.exchange(http, id) { response ->
        recover({
            response.decode()
            true
        }) { problems: Flow<ValidationProblem> ->
            problems.collect { report(it) }
            false
        }
    }
