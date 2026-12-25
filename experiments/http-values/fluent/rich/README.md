# Rich errors and Raise at the HTTP client boundary

[Executable example](Booking.kt) · [Rejected calls](Wrong.kt) · [KMP session tests](../SessionTest.kt)

The client looks up a hold and then confirms it. Either call can lose access.
Confirmation can also discover that the hold expired. The server, codecs and
KSP-generated `StaffClient` use the project's Kotlin 2.5.0. Only the JVM consumer
uses the experimental compiler. The checks exercise the actual in-memory HTTP
handler through a credential-aware client.

## One contract and two ways to consume it

With Arrow, the return value is the ticket. In the [stable example](../SessionTest.kt)
the surrounding application supplies a `Raise<BookingFailure>`. The access handler
maps either denial to `SignInRequired`. `Refusal` is another subtype of the same
application-owned sealed interface.

```kotlin
context(_: Raise<BookingFailure>)
suspend fun book(client: StaffClient, seats: Int): Ticket =
    client.session(onAccess = { raise(SignInRequired) }) { staff ->
        val held = staff.lookup(7)
        staff.confirm(held.key to Order(seats))
    }
```

With rich errors the public result can enumerate both failure cases even though
the errors have no shared application superclass.

```kotlin
error object SignIn
error object Expired
typealias BookingError = SignIn | Expired

suspend fun StaffClient.book(seats: Int): Ticket | BookingError
```

The [implementation](Booking.kt) translates `Unauthorized` and `Refusal.Expired`
at the boundary. An application can inspect the result with an exhaustive `when`,
or map the success using `book(2)|.key`. The latter preserves either error.
The compiler rejects a `when` expression that forgets `SignIn`.

## What compiled

| Compiler | JVM result |
|---|---|
| 2.5.0 | `-Xrich-errors` is unrecognized. `-XXLanguage:+RichErrors` is test-only and refused on the command line. |
| 2.5.20-Beta1 | `-Xrich-errors` compiled and ran the HTTP client and Arrow bridge. |
| 2.5.20-dev-9361 | Same positive and negative outcomes as Beta1. |

The most promising combination is `Raise<SignIn | Expired>`. The [bridge](Booking.kt)
uses an exhaustive conversion into that receiver and the following generic conversion
back to a return value. The tests round-trip success, expired hold and denied access.

```kotlin
inline fun <T : NonError, E : RichError> result(block: Raise<E>.() -> T): T | E =
    recover<E, T | E>({ block() }) { it }
```

Explicit type arguments to `recover` matter here. In an inference probe with an
error-only return from its recovery lambda, the compiler tried to use the error
union alone as the result type. A fully generic reverse conversion using
`is RichError` also failed to narrow the value to `E`. The concrete `when` avoids a cast.

## Why the generic builder still needs a design

```kotlin
// Accepted on both 2.5.20 compilers
fun <T : NonError, E : RichError> withAccess(value: T | E): T | SignIn | E = value

// Rejected on both
fun <A : RichError, E : RichError> two(error: E): Ticket | A | E = error
```

A concrete shared failure can join one generic error parameter. Two independently
generic errors can overlap. Even `T : Any` leaves open the possibility of an
error, hence the `NonError` bound. Our builder composes independent authentication
and operation outputs. A generic `A | E` cannot replace that step on these compilers.

The short-term choice is to keep the separate server error types, expose a flat
application error through the session, and evaluate rich errors at concrete client
boundaries. The current generator does not generate native unions. A generator
would need concrete error declarations and mappings for existing classes and enums.
The probe does not test rich-error compilation for Wasm or Native, serialization of
rich errors, or performance.

## Sources and reproduction

I inspected the [Kotlin proposal](https://github.com/Kotlin/KEEP/blob/a421a824c8909a7e2ad81cc2fc0526d3a478e9fe/proposals/KEEP-0462-rich-errors.md#L119-L160),
its [generic parameter rules](https://github.com/Kotlin/KEEP/blob/a421a824c8909a7e2ad81cc2fc0526d3a478e9fe/proposals/KEEP-0462-rich-errors.md#L238-L252)
and Arrow 2.3.0's [Raise](https://github.com/arrow-kt/arrow/blob/4c85819ff796a16709a79a877e3a3cf87eca3017/arrow-libs/core/arrow-core/src/commonMain/kotlin/arrow/core/raise/Raise.kt#L149-L210)
and [recover](https://github.com/arrow-kt/arrow/blob/4c85819ff796a16709a79a877e3a3cf87eca3017/arrow-libs/core/arrow-core/src/commonMain/kotlin/arrow/core/raise/Raise.kt#L341-L353)
directly in the [reference checkouts](../../../../research-frameworks/README.md).
The proposal uses `Value` and `Error` in examples. These builds accepted
`NonError` and `RichError`. The compiler probes determine the table above.

Run `python3 experiments/http-values/fluent/rich/run.py` from the repository root.
It builds the stable API first and fetches the pinned JVM compilers and libraries
from Maven Central and the JetBrains dev repository into a temporary directory.
Availability of the dev artifact depends on JetBrains' retention policy.
