# 10. `HEAD` for every `GET`, and `405 Method Not Allowed` with `Allow`

## Problem

`routes(…)` answers only the methods that its routes declare. Two consequences:

- **`HEAD` on a `GET` route is 404.** Found when the Worker spike (`experiments/cloudflare-worker`) ran in workerd:
  `curl -I /health` answered `404`, and `GET /health` answered `200`. It is the same on every engine, because it is
  the router. RFC 9110, 9.1: "All general-purpose servers MUST support the methods GET and HEAD." Every engine
  already drops the body of a response to `HEAD` (`docs/engines.md`, B5). Only the route is missing.
- **A path that has routes, with a method that has none, is 404.** RFC 9110, 15.5.6, says 405 with an `Allow` header
  that lists the methods that the path has. This item is in PLAN.md's core list without an issue.

`Router` (`http/src/Router.kt`, b9ac718) keeps one tree per method, so both are a look into the other trees.

## Decisions

1. **`HEAD` falls back to `GET`.** When no route declares `HEAD` for the path, the `GET` route answers, and the engine
   drops the body. A route that declares `HEAD` itself still wins. Alternative: an opt-in (`routes(…, head = true)`).
   But RFC 9110 says MUST. Ktor needs its `AutoHeadResponse` plugin. Spring and Go's `net/http` (since 1.22)
   answer `HEAD` for `GET` without being asked. From their sources: http4k's routing has no fallback, and http4s has
   one as an opt-in middleware, `DefaultHead`, which tries the routes with `HEAD` first and then with `GET`, and
   drains the body. Ours does the same, without being asked.
2. **405, and its `Allow`.** On a miss, the router asks the other methods' trees for the same path. If any matches,
   the answer is 405 with `Allow: GET, HEAD, …` in the order of the routes. Otherwise it is 404, as today. The cost
   is paid only by a request that misses. From their sources: http4k answers 405 for a path whose method does not
   match (`Method.asRouter()` has `notMatchedStatus = METHOD_NOT_ALLOWED`), without `Allow`; http4s answers 404,
   as its routes are a partial function.
3. **`OPTIONS`**, answered with the same `Allow` when no route declares it: later, with CORS (PLAN, Features).

## Built (2026-12-20)

- `routes(…)`: a miss tries `GET` for a `HEAD`, then asks `Router.allowed(path)` for the methods that have a route
  for the path, with `Path.match`: a capture that does not parse is another path, as for routing. `HEAD` is listed
  after `GET` when it has no route of its own. The trees are kept in a `LinkedHashMap`, in the order of the first
  route of each method, which is the order of `Allow`.
- `HttpClient(handler)`, the client in memory, drops the body of a response to `HEAD` and of a 1xx, 204 or 304, as
  every engine does (`docs/engines.md`, B5). Without it a test in memory saw a body that no engine sends.
- The handler of a route that answers a `HEAD` sees a request of `GET`, as in http4s's `DefaultHead`.

## Tests

In `RoutesTest`:
- `HEAD` on a `GET` route gives the status and headers of the `GET`.
- A declared `HEAD` route wins over the fallback.
- `PUT` on a path with only `GET` and `DELETE` gives 405 and `Allow: GET, HEAD, DELETE`.
- A path with no route at all is still 404.

In `http-engine-tests`: `HEAD` on a `GET` route has no body on every engine.
