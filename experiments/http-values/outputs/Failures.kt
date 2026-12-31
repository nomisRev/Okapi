package tickets

import arrow.core.left
import arrow.core.right
import http.*
import kotlinx.serialization.Serializable

@Cases sealed interface ConfirmFailure
@Cases sealed interface CancelFailure
@Cases sealed interface Shared : ConfirmFailure, CancelFailure

@Serializable data class Missing(val key: Int) : Shared
data class Limited(val retryAfter: Int) : Shared
data object Expired : ConfirmFailure
data object AlreadyUsed : CancelFailure

val missing = case(Status.NotFound, json<Missing>()).description("Hold not found")
val limited = case(Status.TooManyRequests, Header.int("Retry-After"))
    .transform(::Limited, Limited::retryAfter)

// No generator. The split exists only when writing a response.
val manualShared: Output<Shared> = output(missing, limited) { error ->
    when (error) {
        is Missing -> error.left()
        is Limited -> error.right()
    }
}
val manualConfirm: Output<ConfirmFailure> = output(manualShared, case(Status.Conflict).transform({ Expired }, {})) { error ->
    when (error) {
        is Shared -> error.left()
        Expired -> Expired.right()
    }
}
