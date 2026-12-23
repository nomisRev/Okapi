---
name: value-classes-and-2-5-features
description: "Domain primitives in typed-http are @JvmInline value classes; FullValueClasses was measured and left off, CollectionLiterals is on"
metadata:
  node_type: memory
  type: project
  originSessionId: 2e8e0c4b-26c4-45d4-a491-376cdb898495
  modified: 2026-12-19T21:16:02.527Z
---

The user wants strong domain types everywhere (no raw Int/String for statuses, ports, schemes) with no allocation on the hot path, and is fine with experimental Kotlin 2.5.0 features.

Measured on 2026-12-19 with the 2.5.0 compiler:
- `-XXLanguage:+FullValueClasses`: a `value class` without `@JvmInline` compiles to an ordinary identity class on the JVM (allocates). With `@JvmInline` the bytecode is identical with or without the flag; the only difference is the pre-release bit in metadata (`xi` 48 → 50), which a release compiler refuses to read. So it is left off.
- Multi-field `@JvmInline` value classes are refused ("exactly one primary constructor parameter"), so `Origin` stays a data class.
- `-XXLanguage:+CompanionBlocks`: `companion { val GET = … }` gives real static members, so `import X.*` works; no boxing, not pre-release; works on JVM, Wasm and macOS. Chosen for `Method` constants. A caller needs the flag as well (`Method.GET`, bare `GET`, a `when`): found 2026-12-20, kept on purpose ([[typed-http-decisions]]).
- `-XXLanguage:+CustomEqualsInValueClasses`: a typed `equals` is honoured on JVM and Wasm, but on Kotlin/Native it is ignored by `==` and `when` (honoured only when boxed). Unusable while `http` targets macosArm64, so header names stay `String`. Same on 2.5.20-dev-9017 (dev repo https://packages.jetbrains.team/maven/p/kt/dev; Amper cannot use it, so probe with the raw compilers). 2.5.20 also warns that a bare `value class` stops being inline (KT-89772); `@JvmInline` / `inline value class` avoid it.
- `-XXLanguage:+CollectionLiterals` works for List/Set and for types with `operator fun of` in the companion; map literals `["a": 1]` do not parse. It does not mark binaries pre-release. It is on in every module.yaml.
  Used everywhere since 2026-12-23 (Simon asked for it), with `-Xname-based-destructuring=complete`. Without an expected type a literal is a `List`, and of `Int` for whole numbers, without an error: hash lookup lost, `==` with a `Set` or bytes false. So Simon decided: when a `Set` is needed, always write the type (`val X: Set<String> = […]`), a named value for `x in …` too, and the same for bytes (`val expected: List<Byte> = [0, 3]`; Kotlin has no suffix for a byte). A builder stays on either side of a `+` that needs it, where a type cannot be written (a `Set` inside a `Pair`), and for a spread, as `[*xs]` does not parse. He prefers `buildList`/`buildSet` over `mutableListOf`/`mutableSetOf`, which are fine too. Not converted: `experiments/forms` (Simon: "forms are available already") and `experiments/app-edge` (he works on it again soon). Comparing `javap -c` before and after found the silent ones.

**Why:** the user asked to "use full-value-class" too; the measurement is the reason it is not enabled, so do not re-enable it without new evidence (e.g. Valhalla support).
**How to apply:** new domain primitives are `@JvmInline value class X(val v: Int|String)` with `valid(...)` in the companion for engines (so they avoid a boxed `X?`); closed sets are enums.
