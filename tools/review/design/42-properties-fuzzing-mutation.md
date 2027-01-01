# 42. Properties, fuzzing and mutation testing of the text of URLs

**Status (2026-12-23): built.** Laws, Jazzer and PIT. [`Gen.kt`](../../../http/test/Gen.kt) and laws 1 to 8 in
[`LawsTest`](../../../http/test/LawsTest.kt), on every platform. Step 2 and layer 5 of [issue 41](41-text-of-urls-test-plan.md), and Jazzer. Step 1, the tables
of web-platform-tests and the RFCs, is built (`WptTest`, `RfcTextTest`).

The tables check the inputs that someone thought of. This issue is about the inputs no one thought of: laws that hold for every
input, a fuzzer that steers towards the ones that break them, and a measure of what the tests still let through.

## 1. A generator of our own

Decided: no kotest-property ("Kotest dependency sadly brings in a lot"). In `http/test`, about 100 lines, on every platform:

```kotlin
fun interface Gen<A> { fun next(random: Random): A }

fun <A> forAll(gen: Gen<A>, runs: Int = 1_000, seed: Long = Random.nextLong(), law: (A) -> Unit)
// On a failure: the seed, the input, and a smaller input that fails too (shrinking by halving strings and lists).
```

- Strings from alphabets that matter: the troublemakers (`% / ? # [ ] : @ + . \` space, DEL, NUL, `é`, `😀`, U+FFFD,
  U+FEFF), unreserved characters, any Unicode scalar value, and the escapes `%XX`, `%X`, `%`.
- A seed that fails is kept as a fixed case, so that every run checks it again.
- `runs` is 500 on every platform, which takes a few seconds; Jazzer is for the long runs.

## 2. Laws

1. `requestOrNull(m, r.target()) == r` for any segments and query pairs of scalar values.
2. `target()` writes a lone surrogate as U+FFFD, as WHATWG URL does. The law found that the JVM wrote `?` and Wasm and
   macOS U+FFFD; `escaped` now replaces it itself (Simon chose this over refusing it: "if it's your recommendation yes").
3. `escaped` writes only unreserved characters and `%XX` in capitals; decoding it gives the text back.
4. Never a throw: `requestOrNull`, `originOrNull`, `Origin.authority`, `MediaType.parseOrNull`, `members`, `preferred`, the
   reading of `Authorization` answer or give `null` for any string.
5. `Origin(o.toString()) == o` and `originOrNull(o.scheme, o.authority) == o` for any origin.
6. Two spellings that RFC 3986, 6.2.2, calls equal give equal origins and equal paths (`%7e` and `~`, `EXAMPLE` and `example`,
   `:80` and nothing).
7. A path matches what it renders, and `template` equals `target()` for the same captures.
8. `members(list.joinToString(", ")) == list`, for members with quotes and commas inside quotes.

## 3. Jazzer, by hand on the JVM

Decided: Jazzer runs by hand, next to PIT. It is a coverage-guided fuzzer: it keeps an input that reaches a new branch and
mutates it, so it finds what random strings rarely hit.

Built (2026-12-23). No module of its own, and no dependency for `http`: [`FuzzTarget`](../../../http/test/FuzzTarget.kt) takes
bytes, which needs no API of Jazzer, so it sits with the laws in `http/test` and calls laws 1, 3 and 4 as functions.
`FuzzTargetTest` gives it random bytes on every platform, so that it keeps compiling and working.

- `scripts/fuzz.sh [seconds]` compiles the JVM tests, builds the classpath with `scripts/jvm-classpath.py` (from
  `./kotlin show dependencies` and the Toolchain's Maven cache), and runs Jazzer 0.30.0's command line until the first
  finding. `scripts/fuzz.sh build/fuzz/crash-…` runs inputs again. The jar comes from Maven Central, pinned by SHA-256
  (`scripts/tool-jar.sh`), into `build/tools`; its macOS arm64 driver is inside it.
- Its first ten minutes (27 million inputs) found a stack overflow, in law 3 and not in the library: the check that `escaped`
  writes only unreserved characters and escapes was a regex, and Java's regex recurses once for each repetition. It is a loop
  now. The next ten minutes, 24 million inputs and 1177 branches, found nothing.

## 4. PIT, by hand on the JVM

Decided: by hand, not in `./kotlin test`. PIT changes the compiled classes (a `<` into `<=`, a `return null` dropped) and runs
the tests; a change that no test notices is a test that is missing.

Built (2026-12-23): `scripts/mutate.sh [classes]`, PIT 1.31.1 and its JUnit 5 plugin 1.2.3 from Maven Central, pinned like
Jazzer, on the classpath of `jvm-classpath.py`. It reads Kotlin 2.5's classes. A run of `Message.kt` takes 20 seconds; of
`MediaType.kt` and `Format.kt`, two minutes. The report is `build/mutate/index.html`.

What it found, each a test that was missing, now written:

| Where | What no test saw |
|---|---|
| `Message.kt`, host | `%g0`, `{` and `[::g]` accepted; `isHexDigit` took `A`–`F`, which a host, lowercased by then, never has (removed) |
| `Engine.kt`, `unescaped` | `%c2%:0` and `%G0` read; raw non-ASCII and emoji in a target, with and without an escape; a raw lone surrogate read as `?` on the JVM (now U+FFFD, as it is written) |
| `MediaType.kt` | `a/b/c`, `/a/b`, `A/b`, the edges of quoted text, a backslash at the end, more than four parameters, `without` |
| `Format.kt` | the weights of `Accept` (none was tested but `1` and absent), a weight that is not one, a `Content-Type` that picks the second reader, the text of a 415 |
| `Path.kt` | `matches` was only asked about paths it finds; a scalar of your own kept as `Refused` |

What survives, and why no test can kill it:

- Kotlin's own null checks (`Intrinsics.checkNotNull…` removed), the bridge methods of `Map` in `Captured`, the copy of an
  inline function that is never called (`forEachParameter-impl`), and lines past the end of a file: code of an inline
  function, from the standard library or from the file, that Kotlin numbers there. The Arcmutate Kotlin plugin filters these;
  it is not free, and the list is short enough to read.
- Equivalent mutants: a `< 0` that becomes `<= 0` where the index cannot be 0 (`indexOf("://")`, `indexOf(']')` after `[`,
  `indexOf('?')` in a target that starts with `/`); an upper bound that becomes one character wider where that character is
  already refused or accepted (`:` in a host); `isSimple`, a fast path whose slow path gives the same answer; a capacity.
- Not the text of URLs, so left for another issue: `framing` in `Engine.kt`, the optional and default parts in `Format.kt`
  and `Part.kt`, and the constants of `MediaType` that no test names.

## Order

1. ~~The generator, and laws 1 to 3 and 5, which cover targets and origins.~~ Done; 500 inputs a law and run. A mutation
   that leaves `%` unescaped fails laws 1 and 3.
2. ~~Laws 4, 6, 7 and 8.~~ Done, and nothing found. A mutation that makes `members` ignore quotes fails law 8, and one
   that refuses an empty port (`http://a:`) fails laws 4 and 6. Law 6 respells only paths, queries, case and ports: an
   escaped unreserved character in a host (`%61.example` for `a.example`) is kept as written, as `WptTest` says.
3. ~~Jazzer on laws 1, 3 and 4.~~ Done.
4. ~~PIT, and tests for what survives.~~ Done.

What the laws or Jazzer find is fixed under issue 41, step 3, one commit each, with the standard cited.
