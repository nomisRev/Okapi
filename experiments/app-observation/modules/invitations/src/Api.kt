package invitations

import http.*
import http.Method.*
import kotlin.time.Instant
import kotlinx.serialization.Serializable

@Serializable
data class Invitation(val id: Int, val email: String, val invitedBy: String, val expires: Instant)

@Serializable
data class Invite(val email: String)

@Cases
sealed interface ApiError {
    @Serializable
    data class NotFound(val what: String) : ApiError

    @Serializable
    data class Invalid(val problems: List<String>) : ApiError

    data object Unauthorized : ApiError
}

val apiError = Cases.ApiError(
    notFound = case(Status.NotFound, json()),
    invalid = case(Status.UnprocessableContent, json()),
    unauthorized = case(Status.Unauthorized),
).malformed { problems -> ApiError.Invalid(problems.map { it.message }) }

val bearer = Security.bearer()

object Api {
    val invitation = "invitations" / Path.int("id")

    val invite = Endpoint(POST, "invitations", created(json<Invitation>()), apiError) { json<Invite>() }.secured(bearer)

    val find = Endpoint(GET, invitation, ok(json<Invitation>()), apiError)
}

/** The claims of an access token of this API. */
@Serializable
data class Access(val iss: String, val aud: String, val sub: String, val exp: Long)
