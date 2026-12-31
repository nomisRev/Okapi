package planned

import arrow.core.left
import arrow.core.right
import http.*
import kotlinx.serialization.Serializable

// Alternative upstream design. No knowledge of the downstream features.
sealed interface HoldFailure<out E>
sealed interface Common : HoldFailure<Nothing>
@Serializable data class Missing(val key: Int) : Common
data class Limited(val retryAfter: Int) : Common
data class Rejected<out E>(val reason: E) : HoldFailure<E>

val common: Output<Common> = output(
    case(Status.NotFound, json<Missing>()).description("Hold not found"),
    case(Status.TooManyRequests, Header.int("Retry-After")).transform(::Limited, Limited::retryAfter),
) { failure ->
    when (failure) {
        is Missing -> failure.left()
        is Limited -> failure.right()
    }
}

fun <E> Output<Common>.including(local: Output<E>): Output<HoldFailure<E>> =
    output(this, local.transform(::Rejected, Rejected<E>::reason)) { failure ->
        when (failure) {
            is Common -> failure.left()
            is Rejected -> failure.right()
        }
    }
