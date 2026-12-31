# Plain Raise and composable status errors

Run `python3 experiments/night-tide/handlers/plain/run.py` from the repository root.
The runner creates a disposable build from the open experiment, removes the
three role types and uses plain Arrow contexts in the server and generated
clients. It runs its [own tests](PlainTest.kt), two existing Festival
loopback tests, and a [compiler fixture](Checks.kt). It does not rerun
the role-specific suites, which intentionally require a different API.

## One HTTP operation, two declared failure types

```kotlin
val confirm by Endpoint.secured(bearer)
    .errors(Status.Unauthorized)
    .post { "confirm" / int("key") }
    .errors(Status.NotFound)
    .returns(Status.NoContent)
```

The generated operation on the credential-bound client has this type.

```kotlin
suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>) (Int) -> Unit
```

The endpoint still distinguishes authentication and operation outputs for
verification, documentation and encoding. The server supplies both contexts
after verification. A handler can raise either declared status. Missing
credentials prevent the handler from running. A handler-raised 401 with a
supplied bearer token gets the existing invalid-token challenge.

In the storefront, the distinct domain types `Unauthorized`, `Missing`
and `Expired` also work as plain contexts. The caller chooses which to recover.

```kotlin
context(_: Raise<Unauthorized>, _: Raise<Missing>)
private suspend fun OfficeClient.checkout(key: Int): Confirmation =
    attempt(
        { Confirmation(holds.confirm(key), false) },
        { _: Expired -> Confirmation(account().ticket, true) },
    )
```

## Broad recovery

Arrow's contravariant `Raise<Status>` can supply both required capabilities.
The callback accepts every raised status in the block. The endpoint decoder
still throws `UnexpectedStatus` for an undeclared response. A transport
exception also escapes.

| Expression | Success | Declared failure | Kotlin 2.5 result |
| --- | --- | --- | --- |
| `attempt({ confirm(key) }, { s: Status -> s.code })` | `Unit` | `Int` | `Any` |
| `attempt({ confirm(key); Status.NoContent.code }, { s: Status -> s.code })` | `Int` | `Int` | `Int` |
| `attempt({ confirm(key); Status.NoContent }, { s: Status -> s })` | `Status.NoContent` | status object | `Status` |

The success code here comes from the fixed contract. This pattern cannot
reconstruct the actual status of an operation with several success cases.
Explicitly supplying a broad and a narrow handler together makes context
resolution ambiguous. An inner broad handler can consume an upstream
rejection even when the outer route can forward it.

## Where chaining works

The [contracts](Contracts.kt) check two equivalent spellings after selecting
a method. The [append overloads](Chain.kt) preserve the first output, the
request and the operation ID. The comma and chained forms have the same
two contexts, generated client types, status dispatch and OpenAPI responses.
The secured variants retain their additional authentication context.
This experiment adds a second status to a single status. Arbitrary chains
and mixed output codecs are outside this probe.

Declaring a 401 on a public endpoint does not install security. The call
after `secured(bearer)` configures the verifier's error. Selecting a method
starts the operation. Two consecutive calls before method selection are
rejected. Duplicate wire codes are rejected at construction across both
authentication and business errors.

## Remaining constraint

`case(Status.Unauthorized)` and `case(Status.NotFound)` both have Kotlin
payload type `Unit`. Repeated contexts are ambiguous inside a handler,
yet one external `Raise<Unit>` can silently satisfy them both. The regression
test reproduces a 401 becoming a 404 through this path. This prototype
leaves that failure visible. A public API needs to reject indistinguishable
alternatives or require explicit mapping to distinct types. Typed status
objects already distinguish these two cases.
