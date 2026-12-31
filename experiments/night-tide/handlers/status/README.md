# Open HTTP statuses

This variant uses [an open class](Status.kt), the role-aware handlers and a
[Netty adapter](NettyStatus.kt). Run the tests from the repository root with
`python3 experiments/night-tide/handlers/run.py open`. It assembles a temporary
project with a consumer module and a separate Kotlin compiler plugin probe.

```kotlin
@OptIn(CustomStatusCode::class)
object QuotaExceeded : Status(460, "Quota Exceeded")

val reserve = Endpoint.post("holds")
    .errors(QuotaExceeded)
    .returns(Status.NoContent)

val route = reserve.server { raise(QuotaExceeded) }
```

A client matches the number and reconstructs the singleton declared by its
endpoint. Neither a registry of application objects nor the text transmitted
by a peer is necessary. `Status(460, "Quota Exceeded")` is also available
as a plain numeric value for a hand-written response. Use
`.errors(case(status))` when the error has no Kotlin identity beyond Unit.

## What requires opt-in?

[Status](Status.kt) uses [Kotlin's subclass opt-in](https://kotlinlang.org/docs/opt-in-requirements.html#opt-in-to-inherit-from-a-class-or-interface).
A consumer explicitly opts in when declaring a direct subclass, including
an object. The built-ins, `Status(460)`, custom phrases and calls to an
opted-in declaration remain ordinary Kotlin. This works without our plugin.

```kotlin
@OptIn(CustomStatusCode::class)
class CustomStatus(code: Int) : Status(code)

val custom = CustomStatus(460)
val reply = Response(custom)
val dynamic = Endpoint.get("stock").errors(case(custom)).returns(Status.NoContent)
```

Writing `@CustomStatusCode` directly on a subclass propagates the opt-in to
its callers. Both behaviours are exercised in [Custom.kt](../Custom.kt).
Opting in to subclassing does not prove that a class has exactly one value.
Use an object for `.errors(QuotaExceeded)`. A variable-code class can be used
as a response status or with `.errors(case(custom))` and `raise(Unit)`.

## When does a number become a custom type?

`Status(code)` is a numeric lookup. Its table covers the built-ins and
unassigned numbers, without retaining any user objects or discovering
subclasses. In [ChoicesTest](ChoicesTest.kt), two consumers independently
name 460. Both clients read the exact same raw numeric response. One returns
`CapacityReached` and the other returns `Limited`. The table entry remains
unchanged. The chosen endpoint supplies the association through the
[bidirectional case](../open_status.py) it built from its argument. Both
names cannot occupy the same endpoint because the wire response could
never identify which one to return.

## Runtime checks

The direct shortcut checks the static type against the runtime class when
building the endpoint. That rejects a widened `Status`. It cannot distinguish
`CustomStatus(460)` from `CustomStatus(461)`, which share a class.

The [compiler diagnostic](StatusChecks.kt) rejects a variable class at
the declaration. Without the plugin such a class can pass assembly on every
target. The portable write guard then rejects any instance other than the
declared value. The experiment has no runtime metadata dependency.
Wrapping it in `case(status)` deliberately selects a fixed response with a
Unit error and needs no declaration check.

## Choosing an error to recover

The [stock contract](Stock.kt) exercises public and authenticated generated
clients. These bodyless singleton errors all have the same business role.

```kotlin
val reserve by Endpoint.secured(bearer).errors(Status.Unauthorized)
    .post { "reserve" / int("key") }
    .errors(Status.NotFound, Status.Conflict, Status.Gone)
    .returns(Status.NoContent)
```

[Generated overloads](recovery.py) supply one through nine independent Arrow
contexts. Each callback maps a selected failure to the block's result type.
For example, the caller can still propagate 401 and 404.

```kotlin
typealias BuyerAccess = Access<Status.Unauthorized>

context(_: BuyerAccess, _: Raise<Status.NotFound>)
suspend fun StockClient.tryReserve(key: Int): Boolean = attempt(
    { reserve(key); true },
    { _: Status.Gone -> false },
    { _: Status.Conflict -> false },
)
```

The callbacks are outside the block's lexical contexts. Re-raising in one
callback reaches the enclosing scope. A sibling callback cannot intercept it.
[Tests](RecoveryTest.kt) cover cancellation, exceptions, all nine positions,
a generated proxy and recovery of either of two domain errors. The earlier
Either-based operations remain in the comparison fixtures.

The [compiler fixture](../Recoveries.kt) checks missing contexts and ambiguous
handlers. This is capability checking. A handler can go unused. A handler for
`Status` supplies all required status raises and an explicit `Any` handler can
consume unrelated domain failures too. Neither satisfies `Access`. Prefer
specific parameter types for selective recovery. A block can contain several
calls, so the handler recovers matching failures from any of them.

### Keeping access at the boundary

Authenticated routes already supply access. A helper forwarding a rejection
can use the application alias above. A service translating a rejection to a
domain outcome can instead own a single policy.

```kotlin
private inline fun signedIn(block: context(BuyerAccess) () -> Booking): Booking =
    recoverAccess(block) { Booking.SignIn }

suspend fun confirm(key: Int): Booking = signedIn {
    attempt(
        { client.confirm(key); Booking.Confirmed },
        { _: Expired -> Booking.Refresh },
        { _: Missing -> Booking.MissingHold },
    )
}
```

The client can outlive a call. The adapter creates its access context inside
each invocation and never stores a request's Raise.

### When do roles matter?

`HoldsProbe` uses `.peers(missing, expired)` to compare plain domain contexts
with the existing role-aware `.errors(missing, expired)`. Both generated
client and server work with distinct domain types. The temporary method name
lets both designs coexist. A pair with an Either-valued output previously
matched the triple overload too, so [Choices](Choices.kt) preserves arity.

There are two failure modes for a pair of Unit outputs. Two equally near
`Raise<Unit>` contexts are ambiguous. A single one silently satisfies both.
[CollisionProbeTest](RecoveryTest.kt) reproduces a 409 becoming a 404.
[RoleTest](../RoleTest.kt) preserves both using `Shared` and `Local`. Give
each alternative a distinct domain type, use status objects for empty
errors, or retain roles where the same type has two meanings.

Endpoint support here covers two and three statuses and the two-output
domain probe. Arity nine refers to recovery across arbitrary calls. The
prototype still exposes nested Either types in inferred contract signatures
and lacks some documentation, streaming and access-mapping overloads.

## Catalogue policy

The [IANA registry](https://www.iana.org/assignments/http-status-codes/)
dated 2026-12-08 contains 64 individual codes. All are represented, including
the temporary 104 (registration through 2027-11-13), deprecated 305, reserved
306 and 418, and obsolete 510. The historical [teapot name](https://www.rfc-editor.org/rfc/rfc2324#section-2.3.2)
on 418 does not change its [reserved status](https://www.rfc-editor.org/rfc/rfc9110#section-15.5.19).
Representing a number doesn't recommend sending it.

There is no complete registry of private conventions. The experiment also
exposes six [nginx codes](https://github.com/nginx/nginx/blob/master/src/http/ngx_http_request.h)
and eight [Cloudflare codes](https://developers.cloudflare.com/support/troubleshooting/http-status-codes/cloudflare-5xx-errors/)
under separate comments. Some represent internal or logging conventions.
For instance, returning `Status.NoResponse` sets the code to 444. It doesn't
instruct the server to close the connection without a response. These names
and phrases are project choices. An application can always declare its own.

[Tests](ReasonTest.kt) compare the declared objects with the two code sets
and check numeric round trips over the full 100–599 range. The fixed lookup
table is created on first numeric use. It retains 500 shared values, including
422 plain numbers. The Netty adapter caches canonical responses with known
phrases. It never caches arbitrary user phrases.

## What the phrase means

* Equality, hash codes and `toString()` depend only on the number.
* The [HTTP/1.1 status line](https://www.rfc-editor.org/rfc/rfc9112#section-4)
  carries the phrase. The experiment accepts printable ASCII and horizontal
  tabs, including the empty string. This is deliberately narrower than the
  full byte grammar for portability. A raw socket test checks the actual
  response for a custom object, a changed phrase on 404 and an ordinary 200.
* [HTTP/2](https://www.rfc-editor.org/rfc/rfc9113#section-8.3.2) and
  [HTTP/3](https://www.rfc-editor.org/rfc/rfc9114#section-4.3.2) convey
  the numeric status. Never use a phrase as an error discriminator.
* [OpenAPI](OpenApiTest.kt) uses the declared phrase as the default response
  description. An explicit case description takes precedence.

## Compiler diagnostics

[StatusChecks.kt](StatusChecks.kt) uses the resolved type arguments of the
contract. It rejects a variable subclass, numeric construction, a widened
`Status`, a conditional with two different singleton types and explicit
`errors<Status>(Status.NotFound)`. The checker also covers security and
split builders, reordered named arguments and the status chosen by `attempt`. It leaves ordinary
`Output` overloads alone.

The [probe](Probe.kt) runs with a patched copy of the real compiler plugin.
It also exercises the existing bodyless check for nested objects, numeric
codes, custom phrases and a consumer object with a literal constructor argument.
The ordinary test suite runs without the plugin to verify fallback checks.
A generic wrapper or a constructor unavailable from a binary dependency can
hide information from the checker. Endpoint construction and encoding keep
their validation even when the plugin is installed.

## Measuring the change

Run with a JDK on PATH. The runner resolves JMH via the project's Kotlin toolchain.

```shell
cd experiments/night-tide/handlers/status
python3 bench.py /tmp/status-results
python3 bench.py --mixed /tmp/status-results
python3 report.py /tmp/status-results/*.json
```

[Bench.kt](Bench.kt) is a source template. Both variants use the role-aware
server implementation. The inline baseline raises Unit where the open variant
raises the status object. The `failure` control uses an explicit Unit case on
both sides. [JMH](StatusBench.java) consumes escaping responses, booleans,
Netty status objects and checksums from batches of 256 in-memory requests.
The benchmark includes routing but excludes sockets and serialization.
The mixed workload decodes an integer path parameter and sends 75% 204s
and 25% 404s. The isolated Netty workload maps 16 preselected statuses.

The runner uses JMH 1.37 average time with one thread, three JVM forks,
four 350 ms warmups and six 350 ms measured iterations per fork. The
mixed rerun uses five forks. Allocation comes from the GC profiler.
[Results](results.csv) include the JMH error estimate and each fork's mean.
Measurements cover steady state on the JVM. They do not measure startup,
retained heap, Native/Wasm performance or end-to-end HTTP throughput.

## Observations on this checkout

Measured on macOS ARM64 with Kotlin 2.5.0 and Temurin JDK 25.0.5. Numbers
below are mean ns/op, rounded. In the CSV, `inline` is the current integer
representation, `open` is the first open version with a branch per code
and per-call Netty conversion, and `cached` is the version in this directory.
The two latest runner variants are named `roles` and `open` respectively.

| Operation | Inline | First open version | Cached open |
| --- | ---: | ---: | ---: |
| Constant status in Response | 1.45 | 1.58 | 1.48 |
| Response from a known number | 1.92 | 4.02 | 2.50 |
| Response from an unregistered number | 1.92 | 6.31 | 2.31 |
| Convert numeric code and check bodiless | 0.92 | 2.49 | 1.18 |
| Netty status for a known code | 2.13 | 4.42 | 1.18 |

Returning a Response costs 32 B/op in both the inline and cached versions.
The first open implementation allocated 56 B/op for an unknown code.
Caching removed that extra 24 B/op and the extra 8 B/op averaged over the
first Netty conversion workload. Constructing a fresh `Status(code, reason)`
still creates an object. A declared singleton can be reused.

Route results varied across JVMs. The `repeat` rows repeat the inline route
tests with the added `declared` benchmark. A cached success fork averaged
119.59 ns while its siblings averaged 33.66 and 35.83 ns. Even the inline
control alternated between about 281 B/op and 609 B/op for the same code.
The five-fork mixed test measured 213 ± 48 ns inline and 257 ± 49 ns cached
with about 582 B/op for both. The ranges overlap and the builds ran
sequentially. These observations cannot establish an application slowdown
or performance equivalence.

A follow-up (`python3 bench.py --alternate /tmp/status-results`) reverses
the order every other pair and runs with `-Xbatch` so JVM compilation waits
at compilation points. The `pair-*` rows show 155 ns inline and 162 ns cached
averaged across four pairs. Both measured about 713 B/op in every fork.
Each version won two pairs. This run gives a more stable allocation comparison,
but still no consistent timing winner. The isolated numeric lookup cost is
the clearest repeatable trade-off.
