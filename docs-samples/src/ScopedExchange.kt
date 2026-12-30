package samples.scoped

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.recover
import http.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable

@Serializable
data class ValidationProblem(val field: String, val message: String)

// --8<-- [start:scoped-declaration]
val bearer = Security.bearer()
val invalid = case(Status.UnprocessableContent, json.lines<ValidationProblem>())
val validate = Endpoint.secured(bearer).errors(Status.Unauthorized)
    .post { "documents" / int("id") / "validate" }
    .errors(Status.NotFound, invalid)
    .returns(Status.NoContent)
// --8<-- [end:scoped-declaration]

context(_: Raise<Status.NotFound>, _: Raise<Flow<ValidationProblem>>)
private fun validateInput(id: Int): Status.NoContent {
    if (id == 0) raise(Status.NotFound)
    if (id == 2) raise(flow { emit(ValidationProblem("title", "Required")); emit(ValidationProblem("date", "Invalid")) })
    return Status.NoContent
}

val authentication = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { token: String ->
    if (token != "Ada") raise(Status.Unauthorized)
    token
}

// --8<-- [start:scoped-recovery]
// The caller still handles authentication and NotFound. The streamed error is recovered locally.
context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>)
suspend fun validateDocument(client: HttpClient, id: Int, report: suspend (ValidationProblem) -> Unit): Boolean =
    validate.exchange(client, id) { response ->
        recover({
            response.decode()
            true
        }) { problems: Flow<ValidationProblem> ->
            problems.collect { report(it) }
            false
        }
    }
// --8<-- [end:scoped-recovery]

// --8<-- [start:scoped-given]
val versioned = Endpoint.post { "versioned" / int("id") / "validate" }
    .errors(Status.NotFound, invalid).returns(Status.NoContent)
    .given(Header.int("Version"))

context(_: Raise<Status.NotFound>)
suspend fun validateVersioned(client: HttpClient, id: Int, version: Int, report: suspend (ValidationProblem) -> Unit): Boolean =
    versioned.exchange(client, id, given = { version }) { response ->
        recover({ response.decode(); true }) { problems: Flow<ValidationProblem> ->
            problems.collect { report(it) }
            false
        }
    }
// --8<-- [end:scoped-given]

val application = routes(
    validate.server(authentication) { _, id -> validateInput(id) },
    versioned.server { version, id -> if (version != 7) raise(Status.NotFound); validateInput(id) },
)
