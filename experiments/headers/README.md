# Experiment: how to hold the headers of a message

Issue 3 replaced `List<Pair<String, String>>` with `Headers`, a value class over one flat list of strings. This measures that choice against the shapes of other frameworks, on what an engine and a handler do with every exchange.

## The candidates (`src/Candidates.kt`)

| | Shape | As in |
|---|---|---|
| `before` | `List<Pair>` made from Netty's `entries()` | this library before issue 3 |
| `pairs` | `List<Pair>`, copied with `iteratorCharSequence()` | http4k |
| `flat` | `http.Headers`: name, value, name, value… | issue 3 as built |
| `fields` | `List<Field(HeaderName, String)>`; `HeaderName` compares without case and caches its hash | http4s (`Header.Raw`, `CIString`) |
| `map` | `LinkedHashMap<HeaderName, List<String>>` | Ktor (`CaseInsensitiveMap`), Go (`map[string][]string`) |

`HeaderName` is a plain class, not a value class. Custom equality on a value class is ignored on native (issue 3). On a plain class it works everywhere, and it costs an object per name.

`test/CandidatesTest.kt` checks that every candidate gives the same answers (a name in any case, the values of a name in order, the name as it came) and does the same work in the benchmark. It also pins the one difference in behaviour: a map groups by name, so `A: 1, B: 2, a: 3` comes back as `A, A, B`. The order between names and the spelling of the second `a` are lost.

## What is measured (`src/main.kt`)

The request is 12 fields, `Accept` twice, decoded by Netty's own `HttpRequestDecoder`.

- `copy`: what an engine does with every request.
- `lookup`: `Content-Type`, every `Accept`, `Authorization`, and one that is absent, each asked in lowercase.
- `respond`: four fields built.
- `write`: every field visited, into a sum, so Netty's own cost is left out.
- `exchange`: all four.
- `retained`: the heap that one copy keeps alive (100,000 copies held, then a GC). The strings are not in it: every candidate shares them with what Netty decoded.

Time is the median of 7 rounds of 2,000,000 iterations, after 7 rounds of warm-up. Bytes are exact: `ThreadMXBean.getThreadAllocatedBytes` over the same rounds. Each candidate runs in its own JVM, twice.

```sh
for c in before pairs flat fields map; do ./kotlin run -m headers --jvm-args="-da" -- $c 2000000; done
```

## Results (2026-12-20, Apple M4 Max, JDK 25.0.5, Netty 4.2.22)

Fork 1, with fork 2 where it differs by more than 5%. The numbers below are from that one machine.

| | copy | lookup | respond | write | **exchange** | **retained** |
|---|---|---|---|---|---|---|
| `before` | 80 ns, 752 B | 89 ns, 80 B | 10 ns, 152 B | 7 ns | **185 ns, 1000 B** | **404 B** |
| `pairs` | 49 ns, 376 B | 88 ns, 80 B | 10 ns, 152 B | 7 ns | **134 ns, 624 B** | **403 B** |
| `flat` | 37 ns, 152 B | 69 ns, 48 B | 5 ns, 88 B | 6 ns | **120 ns, 248 B** | **156 B** |
| `fields` | 48 ns, 664 B | 71 ns, 48 B | 10 ns, 152 B | 7 ns | **154 ns, 880 B** | **704 B** |
| `map` | 219–389 ns, 1488 B | 15 ns, 0 B | 36 ns, 464 B | 12 ns | **284–461 ns, 1992 B** | **1480 B** |

What it says:

- **`flat` is the cheapest on every line but lookup.** Per exchange it allocates a quarter of `before` and 40% of `pairs`, and per held message it keeps 39% of what `pairs` keeps.
- **Most of the gain over `before` is `iteratorCharSequence()`**: 752 → 376 B in the copy, with the shape unchanged. The flat list takes it from 376 to 152 B.
- **`fields` (http4s) costs 3.5× the allocation of `flat`**, mostly a `HeaderName` and a `Field` per header. Its lookups are no faster: `equals` still compares the text without case.
- **`map` has the only fast lookup**, 15 ns for four with no allocation, against 69 ns. But its copy is 6–10× slower, and it allocates 8× more per exchange. A handler would need dozens of lookups per request before the map pays off.
- **The lookup allocation (48 B)** is the list that `all("Accept")` returns, and is the same for `flat` and `fields`.

Since issue 5, `flat` strips CR, LF and NUL from what a handler writes, and its `copy` uses `addUnsafe`, as the engines do. The cost of that is in issue 5: `respond` went from 5.2 to 6.5 ns, and the rest did not move. Since issue 18 a value is also trimmed and checked for a character above U+00FF: `respond` went to 7.4 ns, and a value of 907 characters from 110 to 540 ns (the issue has the variants tried).

## Not measured

- Wasm and native: there, a `Pair` and a `HeaderName` are objects too, but the costs differ.
- `HeaderName` interned for the names that Netty knows (as `AsciiString` constants), which would take the allocation of `fields` closer to `pairs`.
- A `HeaderName.equals` that compares the cached hashes before the text.
