package checks

import arrow.core.raise.Raise
import http.*
import tickets.*

context(_: Access<Status.Unauthorized>, _: Raise<Status.NotFound>)
private suspend fun partial(remote: StockClient) {
    attempt({ remote.reserve(1) }, { _: Status.Conflict -> }, { _: Status.Gone -> }) // typed callbacks
    attempt({ remote.reserve(1) }, { _: Status.Conflict -> }) // omitted gone
    attempt({ remote.reserve(1) }, { _: Status.Gone -> }, { _: Status.Gone -> }) // duplicate callback
    attempt({ remote.reserve(1) }, { _: Status -> }, { _: Status.Conflict -> }) // overlapping callback
    attempt({ remote.reserve(1) }, { _: Status -> }) // broad callback
}

private suspend fun withoutAccess(remote: StockClient) {
    attempt({ remote.reserve(1) }, { _: Any -> }) // broad cannot access
}

context(_: Access<Status.Unauthorized>)
private suspend fun domains(remote: HoldsProbeClient) {
    attempt({ remote.confirm(1) }, { _: Missing -> }) // omitted expired
    attempt({ remote.confirm(1) }, { _: Expired -> }, { _: Missing -> }) // reverse peers
}

private fun same(auth: Authentication<OfficeToken, String, Status.Unauthorized>) {
    val endpoint = Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "api" / int("key") }.peers(case(Status.NotFound), case(Status.Conflict)).returns(Status.NoContent)
    val call = endpoint.client(HttpClient { Response(Status.Conflict) }.with(bearer) { OfficeToken("Ada") })
    endpoint.server(auth) { _, key -> call(key) } // two identical peers
}
