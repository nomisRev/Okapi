# Experiment: what `routes(…)` costs to find the route of a request

`routes(…)` asked every route in turn, in the order given, until one answered. It now searches a tree (`http/src/Router.kt`), and asks only the candidates, the most specific first: a word before a capture, a capture of a type before a plain string. `http/test/RoutesTest.kt` pins the rules that both follow.

## The route tables (`resources/`)

Three real APIs from the API Guru corpus (`~/Developer/OpenAPI-kt`, snapshot of 2026-12-03), one operation per line. In that corpus the median API has 8 operations and the 90th percentile has 74.

| | Routes | Captures |
|---|---|---|
| `qualtrics` | 8 | the median API |
| `twitter` | 80 | Twitter API v2, near the 90th percentile |
| `github` | 938 | GitHub v3 REST, among the largest; 859 routes have a capture, up to 5 |

```sh
python3 -I extract.py ~/Developer/OpenAPI-kt/exploration/build/census-2026-12-03/specs/a784c070029a350fe26d.json > resources/github.routes
```

`twitter` is `4c9053fecb61e923cb65.json`, `qualtrics` is `08af0dc65808e635a043.json`. A capture is an `int` when its schema says integer and a `string` otherwise. Every route answers its own index as `text()`, so `test/TableTest.kt` can tell which route answered: in all three tables each request is answered by its own route.

## What is measured (`src/main.kt`)

Per request, through the `HttpHandler` that `routes(…)` returns, called with no coroutine machinery (no handler suspends):

- `one`: a table of the first route alone, asked for that route. The cost of the handler with no search.
- `first`: the whole table, asked for its first route.
- `all`: the whole table, asked for each of its routes in turn.
- `miss`: the whole table, asked for `GET /nowhere/at/all`: a 404.

Time is the median of 7 rounds of 200,000 requests, after 7 rounds of warm-up; bytes are what the thread allocated. Each table runs in its own JVM.

```sh
for t in qualtrics twitter github; do ./kotlin run -m routing --jvm-args="-da" -- $t; done
```

## Results (2026-12-20, Apple M4 Max, JDK 25)

Two forks each, before (`6a62a69`) and after, alternating. The range is the two forks.

| | before | after |
|---|---|---|
| `qualtrics` one | 71 ns, 632 B | 109–113 ns, 632 B |
| `qualtrics` all | 87–91 ns, 1119–1167 B | 81–83 ns, 767 B |
| `qualtrics` miss | 59–68 ns, 784 B | 9–10 ns, 56 B |
| `twitter` first | 37–39 ns, 384 B | 64–78 ns, 384 B |
| `twitter` all | 500–722 ns, 4753 B | 160–316 ns, 796–852 B |
| `twitter` miss | 623–821 ns, 6992 B | 10–11 ns, 56 B |
| `github` first | 31–94 ns, 384 B | 34 ns, 384 B |
| `github` all | 5609–7044 ns, 42140 B | 172–173 ns, 731 B |
| `github` miss | 10781–11607 ns, 82704 B | 9 ns, 56 B |

What it says:

- **Before, a request cost about 6 ns and 44 B for each route in front of its own, and a 404 cost that for every route.** Each route was asked through its `suspend` handler, and calling a suspend lambda allocates its coroutine: 88 B for each route that said no, even for a path of another length.
- **After, a 404 is 9–11 ns and 56 B at any size**, and a request for GitHub is 30× faster with 1/57 of the allocation.
- **The search costs 15–20 ns for a path of 3–5 segments**: one `HashMap` lookup per segment, and a lookup that hits compares the text, since the request's strings are not the tree's. Before, the first route compared the same words but was the only one asked. That is the price on `one` and `first`, and the median table (`qualtrics all`) is already ahead.
- A walk in a loop instead of the recursion was measured, and was no faster.
- `Router` keys its trees by `method.name`: with a `Method` key every request boxed one (16 B). The search returns an index, not a route or a list, and does not suspend: a `suspend` search allocated its continuation (64 B).

## Not measured, and left as it is

- A route that is a candidate matches its path again, and parses its captures twice: once to match (`Scalar.accepts`), once to read. A capture that does not parse throws, with a message, before the next candidate is asked.
- A route inside `around { }` matches its path three times: `answers`, then the route itself.
- `Path.match` allocates a `LinkedHashMap` for the captures of each route that matches.
- Wasm and native.
