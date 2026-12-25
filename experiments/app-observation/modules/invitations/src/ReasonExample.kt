package observation

import http.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Two versions of one public error. The Kotlin type was renamed between them.
@Serializable
@Cases
internal sealed interface Before {
    @Serializable
    @SerialName("invitation.missing")
    data class NotFound(val what: String) : Before
}

@Serializable
@Cases
internal sealed interface After {
    @Serializable
    @SerialName("invitation.missing")
    data class Absent(val what: String) : After

    @Serializable
    data class InvalidInput(@SerialName("message") val detail: String) : After

    @Serializable
    data object Unauthorized : After
}

internal val before = Cases.Before(notFound = case(Status.NotFound, json()))
internal val after = Cases.After(
    absent = case(Status.NotFound, json()),
    invalidInput = case(Status.BadRequest, json()),
    unauthorized = case(Status.Unauthorized, reason = "denied"),
)
