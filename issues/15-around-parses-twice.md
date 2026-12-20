# 15. A route inside `around { }` parses its captures twice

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
3. **Split only a route inside `around { }`.** `Route` keeps its one lambda for the plain case. `around` builds a
   route from an internal `match` and `answer` of the route it wraps. The 88 B, if it is still there, is paid only
   by a wrapped route, which already pays 88 B for the middleware (`wplain` − `plain`). Not built; it needs the
   same measurement on the three platforms.

Undecided. Option 3 looks like it has neither cost, if the measurement agrees.
