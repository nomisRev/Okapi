# 15. A route inside `around { }` parses its captures twice

**Closed on 2026-12-21: option 1, a documented cost.** Splitting the match from the answer would save the second parse for a
typed capture inside `around { }`, and cost every request 88 B on the JVM. The cost is in the documentation of
`Route.around`. If it ever matters on Wasm, the prototype of option 4 is `15-around-parses-twice.diff`.

## Problem

`Route.around` (`http/src/Middleware.kt`) runs the middleware only for a request that the route answers. To know that,
it matches the path (`Path.matches`), and then the route itself matches it again to read the captures. A capture
of a type (`Int`, `Uuid`, `Instant`…) is parsed both times. A plain `String` capture costs nothing the second time.

A route that is not inside `around { }` parses once (181cc50): matching keeps the values that it parsed.

## What it costs

`experiments/routing`, the `qualtrics` table, `/orgs/{org: Uuid}/repos/{repo: Uuid}` (2026-12-20, Apple M4 Max; JDK 25,
Kotlin/Native release, Node 22 with the Wasm release build). Native and Wasm give no bytes.

| per request | JVM | native | Wasm |
|---|---|---|---|
| the route alone (`uuids`) | 183 ns, 888 B | 514 ns | 969 ns |
| inside a middleware that does nothing (`wuuids`) | 230 ns, 1040 B | 699 ns | 1535 ns |
| what a middleware costs a route of words (`wplain` − `plain`) | 11 ns, 88 B | 51 ns | 60 ns |
| so, the second parse of two UUIDs | 36 ns, 64 B | 134 ns | ~490 ns |

On Wasm, the second parse adds half again to the request. An `Int` costs far less to parse than a UUID.

## The fix that was measured and reverted

Splitting a `Route` into `match: (Request) -> Incoming?` and `answer: suspend (Incoming) -> Response` lets
`around` match once and hand the match on. It was built and measured on the JVM: every request, inside `around` or
not, allocated 88 B more (the `Incoming`, 32 B, and an empty `LinkedHashMap`, 56 B). Today the match and the answer are
one compiled lambda, so the JVM's escape analysis keeps both off the heap. Split in two, the match escapes. See the
message of 942465d.

Kotlin/Native and Wasm have no escape analysis: they allocate those objects today too. So the split probably costs
them nothing. This was not measured.

## The trade-off

| | parse twice (today) | split every route |
|---|---|---|
| who pays | a route inside `around { }` with a typed capture | every request, on the JVM |
| JVM | +36 ns, +64 B (two UUIDs) | +88 B |
| native, Wasm | +134 ns, +490 ns (two UUIDs) | probably nothing |

Two ways to weigh it:

- **A feature's cost falls on the requests that use it.** Parsing twice costs only the routes that are inside a
  middleware. The split costs every request. By this rule, today's choice stands.
- **The platform where it costs the most.** On Wasm (Cloudflare Workers, `http-fetch`) the second parse is the
  larger cost by far. By this rule, the split wins, at least off the JVM.

## Options

1. **Keep it.** Document that a typed capture in a wrapped route is parsed twice.
2. **Split every route.** One parse everywhere; +88 B a request on the JVM.
3. **Split only a route inside `around { }`.** Not possible as written: a middleware hands `next` a request and
   nothing else, so the match of the check cannot reach the route through a second lambda. It needs a carrier: see
   option 4.
4. **Keep the match on the request.** Built as a prototype and measured; not in main. Below.

Option 4 removes the cost, but Simon is not confident in it.

## Option 4: the prototype (2026-12-20)

`15-around-parses-twice.diff`, against e41527f (it applies again since issue 19). About 25 lines:

```kotlin
// Request: not a part of equals, and a copy has none
internal var matched: Captured? = null

// Path: the names array is the path's own, so it says which path the captures are of
internal fun match(request: Request): Map<String, String>? =
    request.matched?.takeIf { it.names === names } ?: match(request.path)

// Route.around, for a path with a typed capture (one of plain strings keeps the check without captures)
val captures = path.match(request) ?: return@Route null
request.matched = captures as Captured
try { wrapped(request) } finally { request.matched = null }
```

`Endpoint.match` reads `path.match(request)`, so a plain and a secured route find the captures there.

Measured, today against the prototype, two runs each; JDK 25, Kotlin/Native release, Wasm release in Node 22:

| | today | prototype |
|---|---|---|
| `wuuids`, JVM | 168–171 ns, 824 B | 136–140 ns, 768 B |
| `wuuids`, native | 700 ns | 549–553 ns |
| `wuuids`, Wasm | 1,509–1,546 ns | 1,023–1,031 ns |
| `all`, `uuids`, `plain` (no middleware) | | the same on the three platforms, bytes too on the JVM |
| `around` (whole table) | | native 4% slower on `qualtrics`, the same on `github`: noise |
| one `Request`, JVM | 40 B | 40 B: the field fits the padding |

On native and Wasm a `Request` may grow by one reference: neither says what it allocates.

### An independent review (another model, given the diff and the code, not these conclusions)

It found no realistic wrong answer. What makes it safe is not the clear in `finally`, but two facts: each path has its
own `names`, and `Request.path` is a `val`. So `matched` is null, or that path's match of that request.

- **Wrong answers, contrived.** A middleware that mutates the list a request was built from (`segs[1] = "8"`) before
  `next`: the handler reads the old capture. On Kotlin/Native, one `Request` on two threads at once with no hand-off
  could see a `Captured` half built; the JVM is safe, its fields are final.
- **A difference that shows.** A `transform` with an effect runs once, not twice, and not again when a middleware
  retries `next`.
- **The saving lost, the answer right.** A middleware that hands on `request.copy(headers = …)`, the usual shape for
  one that adds a header; nested `around` with a retry, since the inner `finally` clears it; `next` after the
  wrapped call returned; a scalar of your own, which parses with an exception and is parsed twice anyway.
- **No problem found.** `HEAD` after `GET` (a copy), secured routes (the same `Path`), `prefixed` paths (their own
  `names`), paths of plain strings, transforms that read null, equality, the cast to `Captured`.

What it would change: drop the `finally`, which correctness does not need, and let `copy` keep `matched` when the
path is the same list. That keeps the saving for a middleware that adds a header and for nested retries. Then the
benchmark must give the scenarios inside `around` a new request each time, or a reused one never parses again. Tests
it asks for: nested `around`, a retry, a `copy(path = …)`, `next` called concurrently.

Simpler ways it weighed: a private copy of the request that carries the match as a `val` (`Request` stays immutable;
about 40 B more for each wrapped request with a typed capture), and a coroutine-context element (worse: it allocates,
and adds a lookup to every route).

Why it is not in main: a hidden mutable field on a public class, whose safety rests on no one mutating the list a
request was built from.
