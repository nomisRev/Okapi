package checks

import http.*
import tickets.*

private suspend fun denied(client: HoldsProbeClient) {
    attempt({ client.confirm(1) }, { _: Expired -> }, { _: Missing -> }, denied = { _: Status.Unauthorized -> }) // typed denial
    attempt({ client.confirm(1) }, { _: Expired -> }, { _: Missing -> }, { _: Status.Unauthorized -> }) // bare denial
    attempt({ client.confirm(1) }, { _: Expired -> }, { _: Missing -> }, denied = { _: Status.Forbidden -> }) // wrong denial
    attempt({ client.confirm(1) }, { _: Expired -> }, { _: Missing -> }, denied = { _: Status -> }) // widened denial
    attempt({ client.confirm(1) }, { _: Expired -> }, denied = { _: Status.Unauthorized -> }) // lost missing
}

private suspend fun login(error: Status.Unauthorized) = Unit

private suspend fun byReference(client: HoldsProbeClient) {
    attempt({ client.confirm(1) }, { _: Expired -> }, { _: Missing -> }, denied = ::login) // named reference
}
