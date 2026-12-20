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
   answer `HEAD` for `GET` without being asked. http4k and http4s are still to compare from their sources.
2. **405, and its `Allow`.** On a miss, the router asks the other methods' trees for the same path. If any matches,
   the answer is 405 with `Allow: GET, HEAD, …` in the order of the routes. Otherwise it is 404, as today. The cost
   is paid only by a request that misses.
3. **`OPTIONS`**, answered with the same `Allow` when no route declares it: later, with CORS (PLAN, Features).

## Tests

In `RoutesTest`:
- `HEAD` on a `GET` route gives the status and headers of the `GET`.
- A declared `HEAD` route wins over the fallback.
- `PUT` on a path with only `GET` and `DELETE` gives 405 and `Allow: GET, HEAD, DELETE`.
- A path with no route at all is still 404.

In `http-engine-tests`: `HEAD` on a `GET` route has no body on every engine.
