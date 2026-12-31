# Recovering authentication failures with attempt

Compare the existing `open` design with two alternatives. Each command
creates a disposable copy of Night Tide and runs JVM and compiler checks.

```sh
python3 experiments/night-tide/handlers/run.py open
python3 experiments/night-tide/handlers/run.py wrapped
python3 experiments/night-tide/handlers/run.py callback
```

All three use the same [contract](../status/Stock.kt) with a 401 for a
rejected credential, a 404 for a missing hold and a 409 for an expired hold.
The [booking test](BookingTest.kt) exercises each branch and success with
the same generated client in both alternatives.

## A wrapped error

[AccessDenied](AccessDenied.kt) has an internal constructor. The generated
client requires `Raise<AccessDenied<Status.Unauthorized>>`, `Raise<Missing>`
and `Raise<Expired>`. The existing `attempt` handles all three.

```kotlin
attempt(
    { confirm(key); BookingResult.Confirmed },
    { _: Expired -> BookingResult.Refresh },
    { _: Missing -> BookingResult.MissingHold },
    { _: AccessDenied<Status.Unauthorized> -> BookingResult.SignIn },
)
```

The [compiler probe](Wrapped.kt) rejects constructing the wrapper in a
consumer module, a bare 401 handler and a handler for a wrapped 403.
A consumer can re-raise an existing wrapper. The [runtime test](DeniedTest.kt)
checks that this forwards the original declared error. A handler for
`AccessDenied<Status>` can deliberately cover multiple rejection types.

With `context(Raise<AccessDenied<A>>) Raise<E>.(P, I) -> O`, Kotlin 2.5
reported a shadowed implicit receiver for `raise(refusal)` in BoxOffice.
The [adapter](setup.py) moves both raises into context parameters. This
requires importing Arrow's contextual `raise` in handlers that previously
used the receiver member. Some diagnostics become less specific.

## A named callback

[Named recovery](named.py) keeps `Access<A>` as an independent capability.
The callback receives the original rejection value directly.

```kotlin
attempt(
    { confirm(key); BookingResult.Confirmed },
    { _: Expired -> BookingResult.Refresh },
    { _: Missing -> BookingResult.MissingHold },
    denied = { _: Status.Unauthorized -> BookingResult.SignIn },
)
```

The prototype generates nine overloads for zero to eight business failures
plus one denial. A suspending functional interface for the final argument
lets ordinary positional function overloads retain precedence. Use the
argument name to select this family. The [compiler probe](Named.kt) also
accepts `denied = ::login`. The real generated client needed a type on
the lambda parameter when the body ignored it. The SAM callback can suspend
but cannot perform a non-local return. Allocation cost is unmeasured.

## The deciding test

Inside an authenticated proxy, wrap a generated client call with a generic
business fallback.

```kotlin
attempt({ upstream.confirm(key) }, { _: Any -> Unit })
```

| [Boundary test](BoundaryTest.kt) | Open | Wrapped | Named callback |
| --- | --- | --- | --- |
| Missing incoming credential | 401 | 401 | 401 |
| Upstream rejects the proxy's credential | 401 | 204 | 401 |
| Generic fallback can supply access on its own | No | Yes | No |

The final row is a [compile-time check](../Recoveries.kt). Arrow's
`Raise` is contravariant. The inner `Raise<Any>` can supply every required
business context and the wrapped denial context. The callback returns Unit,
so the proxy sends the endpoint's success response. The upstream request
still failed. No variant admits a caller without incoming authentication.

Prefer the named callback if a single recovery expression is important.
The open design remains the smallest implementation. Both preserve the
separation between generic business recovery and upstream authentication.
