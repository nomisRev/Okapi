# Route matching on real API tables

`routes(…)` asked every route in turn, in the order given, until one answered. It now searches a tree (`http/src/Router.kt`), and asks only the candidates, the most specific first: a word before a capture, a capture of a type before a plain string. `http/test/RoutesTest.kt` pins the rules that both follow.

## The route tables (`src/tables/`)

Three real APIs from the API Guru corpus (`~/Developer/OpenAPI-kt`, snapshot of 2026-12-03), one operation per line, in a Kotlin string so that every platform reads it. In that corpus the median API has 8 operations and the 90th percentile has 74.

| | Routes | Captures |
|---|---|---|
| `qualtrics` | 8 | the median API |
| `twitter` | 80 | Twitter API v2, near the 90th percentile |
| `github` | 938 | GitHub v3 REST, among the largest; 859 routes have a capture, up to 5 |

```sh
python3 -I extract.py ~/Developer/OpenAPI-kt/exploration/build/census-2026-12-03/specs/a784c070029a350fe26d.json github > src/tables/github.kt
```

`twitter` is `4c9053fecb61e923cb65.json`, `qualtrics` is `08af0dc65808e635a043.json`. A capture is an `int` when its schema says integer and a `string` otherwise. Every route answers its own index as `text()`, so `test/TableTest.kt` can tell which route answered: in all three tables each request is answered by its own route.

## What is measured (`src/Bench.kt`)

Per request, through the `HttpHandler` that `routes(…)` returns, called with no coroutine machinery (no handler suspends):

- `one`: a table of the first route alone, asked for that route. The cost of the handler with no search.
- `first`: the whole table, asked for its first route.
- `all`: the whole table, asked for each of its routes in turn.
- `miss`: the whole table, asked for `GET /nowhere/at/all`: a 404.
- `around`: the whole table, each route inside a middleware that does nothing, asked for each route in turn.
- `fall`: `/users/{id: Int}` and `/users/{name}`, asked for `/users/ada`: the `Int` refuses it, the string answers.
- `caps`: `/a/{w: Int}/b/{x: Int}/c/{y}/d/{z}` alone: what four captures cost.
- `uuids`: `/orgs/{org: Uuid}/repos/{repo: Uuid}` alone: captures that cost more to parse.
- `wuuids`: the same inside a middleware that does nothing: it parses its captures twice ([issue 15](https://github.com/nomisRev/Okapi/issues/15)).
- `plain`, `wplain`: `/orgs/x/repos/y` alone, and inside a middleware that does nothing: what the middleware costs.

Time is the median of 7 rounds of 200,000 requests, after 7 rounds of warm-up. Bytes are what the thread allocated, on the JVM only: Kotlin/Native and Wasm do not say.

This module holds the scenarios, for every platform; `routing-jvm`, `routing-native` and `routing-wasm` run them. Each table in a process of its own, except on Wasm, whose program takes no arguments:

```sh
for t in qualtrics twitter github; do ./kotlin run -m routing-jvm --jvm-args="-da" -- $t; done

./kotlin build -m routing-native -v release
for t in qualtrics twitter github; do build/tasks/_routing-native_linkMacosArm64Release/routing-native.kexe $t; done

./kotlin build -m routing-wasm -v release
node build/tasks/_routing-wasm_buildWasmJsAppWasmJsRelease/routing-wasm.mjs
```

Measure native and Wasm in release: a debug build is not optimised.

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

## Since: the captures of a match (2026-12-20)

One fork each, after `71e0bb2`. `fall`, `caps` and `uuids` do not depend on the table; the GitHub run is shown.

| | qualtrics | twitter | github |
|---|---|---|---|
| one | 108 ns, 440 B | 84 ns, 392 B | 55 ns, 392 B |
| first | 82 ns, 440 B | 67 ns, 392 B | 31 ns, 392 B |
| all | 79 ns, 642 B | 133 ns, 533 B | 171 ns, 620 B |
| miss | 27 ns, 64 B | 30 ns, 64 B | 35 ns, 64 B |
| around | 97 ns, 742 B | 155 ns, 637 B | 203 ns, 773 B |
| fall | | | 110 ns, 800 B |
| caps | | | 186 ns, 768 B |
| uuids | | | 149 ns, 720 B |

What changed, and what it bought:

- **A capture is matched without an exception** (`Scalar.tryParse`, `9788907`): a type that refuses a segment answers a sentinel instead of throwing. `fall` went from 449 ns to 123 ns.
- **The captures of a match are two arrays** (`Captured`, `942465d`), not a `LinkedHashMap`: `github all` 739 B to 609 B, `around` 1044 B to 722 B, `caps` 928 B to 688 B.
- **A capture is parsed once** (`181cc50`): the value that matching parsed is the value the handler reads. `uuids` went from 211–224 ns to 154–161 ns.
- **A 404 now also searches every other method's tree**, for the `Allow` of a 405. That took a miss from 9 ns to 27–35 ns; `71e0bb2` keeps it at 64 B (it was 144 B) by allocating the list of methods only once a method has the path.
- Splitting a `Route` into a match and an answer was measured and reverted: the request and an empty map no longer stayed inside one compiled lambda, and escape analysis lost them (+88 B a request).

## Native and Wasm (2026-12-20, after `9447eab`)

Kotlin/Native release, each table in its own process; Wasm release in Node 22, the three tables in one process. Time alone.

| | qualtrics native | qualtrics Wasm | twitter native | twitter Wasm | github native | github Wasm |
|---|---|---|---|---|---|---|
| one | 476 ns | 524 ns | 335 ns | 390 ns | 648 ns | 308 ns |
| first | 445 ns | 512 ns | 351 ns | 389 ns | 669 ns | 309 ns |
| all | 343 ns | 418 ns | 459 ns | 554 ns | 1073 ns | 686 ns |
| miss | 79 ns | 128 ns | 87 ns | 141 ns | 112 ns | 162 ns |
| around | 354 ns | 479 ns | 564 ns | 642 ns | 1093 ns | 797 ns |
| fall | 454 ns | 580 ns | 453 ns | 579 ns | 951 ns | 583 ns |
| caps | 601 ns | 740 ns | 688 ns | 752 ns | 1207 ns | 751 ns |
| uuids | 548 ns | 964 ns | 556 ns | 968 ns | 1038 ns | 966 ns |

What it says:

- **A request costs 3–12 times what it costs on the JVM.** Neither platform has escape analysis, so every object of a request is allocated, and allocation costs more.
- **On native, the same request costs more next to a larger table.** `fall`, `caps` and `uuids` do not use the table, and still take about twice as long in the process that holds GitHub's 938 routes. The native collector's cost grows with what is alive. Wasm does not show it.
- **Parsing a UUID costs about 280 ns on Wasm**, against about 35 ns on the JVM: `uuids` against `plain`, for each of the two. That is what makes the second parse inside `around` count there ([issue 15](https://github.com/nomisRev/Okapi/issues/15)).
- The rounds are not repeated in fresh processes, so a difference under about 15% says nothing.

## The cost of matching twice

On the eight-route table, parsing two UUIDs again inside `around` cost about
36 ns on JVM, 134 ns on Native and 490 ns on Wasm in the [December 2026 measurements](https://github.com/nomisRev/Okapi/issues/15).
Splitting matching from handling added 88 bytes to every JVM request, even
outside middleware. We kept the second parse. The [alternative prototype](https://github.com/nomisRev/Okapi/issues/15#issuecomment-8218587565)
is available for further measurements.

## Other costs

- The search costs 15–20 ns on the JVM, on a path of 3–5 segments.
- Bytes on native and Wasm.
