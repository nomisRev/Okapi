package checks

import arrow.core.raise.context.raise
import http.*
import tickets.*

private suspend fun denied(client: HoldsProbeClient) {
    attempt({ client.confirm(1) }, { _: Expired -> }, { _: Missing -> }, { _: AccessDenied<Status.Unauthorized> -> }) // typed denial
    attempt({ client.confirm(1) }, { _: Expired -> }, { _: Missing -> }, { _: Status.Unauthorized -> }) // bare denial
    attempt({ client.confirm(1) }, { _: Expired -> }, { _: Missing -> }, { _: AccessDenied<Status.Forbidden> -> }) // wrong denial
    attempt({ client.confirm(1) }, { _: Expired -> }, { _: Missing -> }, { _: AccessDenied<Status> -> }) // widened denial
    AccessDenied(Status.Unauthorized) // fabricated
}

private fun replay(auth: Authentication<OfficeToken, String, Status.Unauthorized>, prior: AccessDenied<Status.Unauthorized>) {
    HoldsProbe.confirm.server(auth) { _, _ -> raise(prior) } // replay
}
