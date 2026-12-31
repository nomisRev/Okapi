package renewals

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.context.either as contextual
import arrow.core.raise.either
import http.attempt
import tickets.*

context(_: Raise<Unauthorized>, _: Raise<Shared>)
suspend fun bad(client: RenewalsClient) = either { client.split(2) } // warn

context(_: Raise<Unauthorized>, _: Raise<Shared>)
suspend fun badContext(client: RenewalsClient) = contextual { client.split(2) } // warn

context(_: Raise<Unauthorized>, _: Raise<Shared>)
suspend fun local(client: RenewalsClient): Either<TooLate, Ticket> = either { client.split(2) }

context(_: Raise<Unauthorized>, _: Raise<Shared>)
suspend fun inferred(client: RenewalsClient) = client.split.attempt(2)

// This author intentionally supplied the type argument.
suspend fun deliberate(client: RenewalsClient) = either<Any, Ticket> { client.split(2) }

// Known blind spot. A common sealed parent can consume more than the author intended.
context(_: Raise<SignInRequired>)
suspend fun common(client: StaffClient<SignInRequired>) = either { client.confirm(2 to Order(1)) }

context(auth: Raise<Unauthorized>, shared: Raise<Shared>)
suspend fun forwarded(client: RenewalsClient) = either { client.split(auth, shared, this, 2) }

context(_: Raise<Unauthorized>, _: Raise<Shared>)
suspend fun verify(client: RenewalsClient): Either<TooLate, Ticket> = forwarded(client)


// An explicitly broad expected result is indistinguishable to this simple check.
suspend fun expectedAny(client: RenewalsClient): Either<Any, Ticket> = either { client.split(2) } // warn
