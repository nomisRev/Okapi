package renewals

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either
import http.attempt
import tickets.*

context(_: Raise<Unauthorized>)
suspend fun missingShared(client: RenewalsClient) {
    client.split.attempt(2) // reject
}

context(_: Raise<Shared>)
suspend fun missingAuth(client: RenewalsClient) {
    client.split.attempt(2) // reject
}

context(_: Raise<Unauthorized>, _: Raise<Shared>)
suspend fun precise(client: RenewalsClient) {
    val result = client.split.attempt(2)
    val wrong: Either<Locked, Ticket> = result // reject
    val widened = either { client.split(2) }
    val tooNarrow: Either<TooLate, Ticket> = widened // reject
}

context(auth: Raise<Unauthorized>, shared: Raise<Shared>)
suspend fun restore(client: RenewalsClient) =
    either { context(auth, shared) { client.split(2) } } // reject
