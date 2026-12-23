# 42. Properties, fuzzing and mutation testing of the text of URLs

**Status (2026-12-23): steps 1 and 2 built.** [`Gen.kt`](../http/test/Gen.kt) and laws 1 to 8 in
[`LawsTest`](../http/test/LawsTest.kt), on every platform. Step 2 and layer 5 of [issue 41](41-text-of-urls-test-plan.md), and Jazzer. Step 1, the tables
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
mutates it, so it finds what random strings rarely hit, such as a `%` at the end of a segment after a surrogate.

- A module of its own, `http-fuzz`, JVM only, so that `http`'s tests get no dependency: one `@FuzzTest` for each law of
  section 2 that takes a string.
- `scripts/fuzz.sh <target> [minutes]` runs one target; a finding is written as a fixed case into the tests of `http`, so that
  JVM, Wasm and macOS check it from then on.
- To check first: that Jazzer's JUnit 5 integration runs under the Kotlin Toolchain's test runner, or else its command line
  with the classpath of `http`.

## 4. PIT, by hand on the JVM

Decided: by hand, not in `./kotlin test`. PIT changes the compiled classes (a `<` into `<=`, a `return null` dropped) and runs
the tests; a change that no test notices is a test that is missing.

- `scripts/mutate.sh` runs PIT's command line on the JVM classes of `http` for `Engine.kt`, `Message.kt`, `Path.kt`,
  `MediaType.kt`, `Format.kt` and `Part.kt`, with the JVM tests of `http`. There is no Gradle or Maven plugin to lean on.
- The goal: no surviving mutant that a test could kill. A survivor that no test can kill (an equivalent mutant) is listed with
  why.
- To check first: that PIT reads the classes of Kotlin 2.5 (inline functions and value classes may give mutants without a
  line).

## Order

1. ~~The generator, and laws 1 to 3 and 5, which cover targets and origins.~~ Done; 500 inputs a law and run. A mutation
   that leaves `%` unescaped fails laws 1 and 3.
2. ~~Laws 4, 6, 7 and 8.~~ Done, and nothing found. A mutation that makes `members` ignore quotes fails law 8, and one
   that refuses an empty port (`http://a:`) fails laws 4 and 6. Law 6 respells only paths, queries, case and ports: an
   escaped unreserved character in a host (`%61.example` for `a.example`) is kept as written, as `WptTest` says.
3. Jazzer on laws 1, 3 and 4.
4. PIT, and tests for what survives.

What the laws or Jazzer find is fixed under issue 41, step 3, one commit each, with the standard cited.
