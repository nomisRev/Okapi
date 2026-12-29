package tickets

import http.*
import kotlinx.serialization.Serializable

@Cases
sealed interface BookingError {
    data object UnknownHold : BookingError
    @Serializable data class Rejected(val seats: Int) : BookingError
}
