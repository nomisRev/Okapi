# Which failure does the caller want to handle?

[Extension functions](Attempt.kt) · [Runtime checks](InferenceTest.kt) · [Compiler checks](Wrong.kt) · [FIR warning](RaiseChecks.kt) · [Warning examples](Probe.kt)

A [renewal](../extensions/Renewals.kt) can fail authentication, fail for
a reason shared with lookup, or fail because it is too late. Its bound
function has the following type.

```kotlin
suspend context(Raise<Unauthorized>, Raise<Shared>, Raise<TooLate>) (Int) -> Ticket
```

The example calls the property `split` to distinguish it from the other
renewal designs in the previous experiment. The same functions work on a
bound value like `val renew = client.split`.

## Choose at the call site

```kotlin
context(_: Raise<Unauthorized>, _: Raise<Shared>)
suspend fun renew(client: RenewalsClient, key: Int) =
    client.split.attempt(key)
```

Kotlin infers `Either<TooLate, Ticket>`. The helper gets the error type
from the declared function signature. It forwards the outer instances
explicitly, then supplies a fresh `Raise` only for the last parameter.

```kotlin
context(access: Raise<A>, shared: Raise<S>)
suspend fun <A, S, E, I, O>
    (suspend context(Raise<A>, Raise<S>, Raise<E>) (I) -> O).attempt(input: I): Either<E, O> =
    either { this@attempt(access, shared, this, input) }
```

There is a second overload for access and one business error. The client
generator stays unchanged. The helper is an ordinary extension on a function
type. It assumes the last context is the error to handle. It can be called
on any function with this shape. It knows neither the HTTP status nor the
semantic role of the parameters.

For a fallback, Arrow already has a good spelling. For a workflow just put
the calls to be covered in the first lambda.

```kotlin
context(_: Raise<Unauthorized>, _: Raise<Shared>)
suspend fun fallback(client: RenewalsClient, key: Int): Ticket =
    recover({ client.split(key) }) { _: TooLate -> Ticket(42) }
```

## Actual control flow

These results come from running the generated client against an in-memory
server. Both outer contexts are available at the call site.

| HTTP outcome | Unconstrained `either { client.split(key) }` | `client.split.attempt(key)` | Typed `recover` above |
| --- | --- | --- | --- |
| 401 | inner `Left(Unauthorized)` | outer access handler | outer access handler |
| 404 | inner `Left(Missing(0))` | outer shared handler | outer shared handler |
| 429 | inner error type also admits `Limited` | outer shared handler | shared context remains available |
| 409 | inner error type also admits `TooLate` | `Left(TooLate)` | `Ticket(42)` |
| 200 | success | `Right(ticket)` | ticket |

The tests check both Arrow's receiver builder and its context-parameter
counterpart on 401 and 404. Both can take over those failures. An explicit
`Either<TooLate, Ticket>` return type on the builder also preserves the two
outer handlers for these disjoint types. An inferred result recorded in a
local variable has already been resolved. Assigning that variable to a
narrower type later fails.

Two more cases matter for the API.

- With outer `Raise<SignInRequired>` and local `Refusal`, both errors are
  subtypes of `BookingFailure`. The unannotated inner block accepts a login
  failure as a `BookingFailure`. The result never mentions `Any`. This is
  valid when a caller wants to collect both, and surprising when the caller
  expects the outer handler to run.
- With two errors of exactly the same type, a type annotation alone cannot
  say which source to handle. The two-context overload forwards the access
  argument explicitly. The test uses two strings and observes the access
  string outside and the operation string inside. If multiple *outer*
  contexts also share a type, callers still have to disambiguate them.

Ordinary exceptions and cancellation escape the helper. It preserves
the normal direct call for callers that propagate every failure. An
unconstrained builder around the entire expression can still absorb the
remaining outer failures.

## What other frameworks do

| Design | Mechanism | Relevance to typed-http |
| --- | --- | --- |
| [Arrow Raise](https://arrow-kt.io/learn/typed-errors/working-with-typed-errors/) | A typed recovery handler fixes the error being handled. [Effect.toEither](https://apidocs.arrow-kt.io/arrow-core/arrow.core.raise/to-either.html) materializes an effect's existing error type. | Use `recover` for fallback. For a value, get the type from the bound endpoint. |
| [Arrow's Retrofit adapter](https://apidocs.arrow-kt.io/arrow-core-retrofit/arrow.retrofit.adapter.either/-either-call-adapter-factory/index.html) | The service method declares an `Either` or `ResponseE` with a concrete error body. | The endpoint decides the result type once. A single error body does not by itself distinguish our three channels. |
| [Effect HttpApi](https://effect.website/blog/module-of-the-week/http-api) | Its [client signature](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http-api/HttpApiClient.ts#L265-L289) includes middleware, protocol and endpoint errors. [catchTag](https://effect.website/docs/v4/error-management/expected-errors) removes a handled tag from the union when the fallback succeeds. | The caller selects one declared error and leaves the rest available. Our helper handles a designated position, with no arbitrary union subtraction. |
| [Tapir](https://tapir.softwaremill.com/en/latest/endpoint/oneof.html) | `errorOutVariant` widens the error type. `errorOutEither` keeps unrelated errors distinguishable in a sum. | A common type is useful for related failures. An unconstrained common type can lose information. |
| [ZIO HTTP](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/endpoint/Endpoint.scala#L1126-L1136) | Independent outputs can produce an `Either`. [outErrors](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/endpoint/Endpoint.scala#L1516-L1542) supports a domain hierarchy. [catchSome](https://zio.dev/reference/error-management/recovering/catching/) applies a partial handler and propagates unmatched failures. | Selective recovery and precise subtraction of handled types are distinct capabilities. |
| [Axum](https://docs.rs/axum/latest/axum/response/index.html) | Its documentation recommends a concrete error type when inference around `impl IntoResponse` and `?` fails. | A concrete boundary helps, even though Axum's example is a compile error and ours compiles. |
| [Ktor](https://ktor.io/docs/client-response-validation.html) | Response validation can translate unsuccessful responses into exceptions. | This puts policy in the HTTP client. It does not expose a statically checked list of remaining business errors. |

The comparisons are based on documentation and source review. The runtime
tests cover this project's Kotlin client. Kotlin's [context resolution](https://kotlinlang.org/docs/context-parameters.html)
and [local inference](https://kotlinlang.org/spec/type-inference.html)
explain why the call site matters. The exact results above are observations
with Kotlin 2.5.0 and Arrow 2.3.0.

## Compiler experiment

The isolated JVM checker warns when an Arrow `either` call resolves to
`Either<Any, …>` or its nullable counterpart and has no explicit error
type argument. It recognizes both builders. The probe verifies the exact
warning lines, including a false positive where the declared return type
deliberately requested `Any`. It skips explicit `either<Any, Ticket>`
and misses the common-parent example. It also examines non-HTTP calls.
These limits make a blanket build error inappropriate.

Run `python3 experiments/http-values/inference/run.py` from the checkout.
The script builds a disposable copy of the preceding experiment and runs
the generated-client tests on JVM, Wasm/JS and macOS Arm64. It checks
invalid calls and the experimental compiler diagnostics separately on JVM.
No production HTTP, checker or Arrow code is replaced.
