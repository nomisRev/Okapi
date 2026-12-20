# Kotlin/Native: `==` and `when` ignore a value class's typed `equals` (CustomEqualsInValueClasses)

Draft for https://youtrack.jetbrains.com/issues/KT. Not filed. Related: KT-24874.

## Summary

With `-XXLanguage:+CustomEqualsInValueClasses`, a value class may declare a typed `equals(other: HeaderName)`.
The JVM and Wasm call it everywhere. Kotlin/Native calls it only when a value is boxed:

- `a == b` and `when (b) { a -> … }` with both sides unboxed compare the underlying `String` and skip the custom `equals`;
- `b in listOf(a)`, `b in setOf(a)` and `(a as Any) == (b as Any)` call it.

So on native the same two values are equal or not depending on how the comparison is written, and the result differs
from the JVM and Wasm for the same common code.

## Versions

- Kotlin 2.5.0, targets `jvm`, `wasmJs`, `macosArm64`
- Also Kotlin/Native 2.5.20-dev-9017 (from `https://packages.jetbrains.team/maven/p/kt/dev`): same result
- macOS 27.2.1, Apple M4 Max

## Reproducer

[`probe/src/HeaderName.kt`](probe/src/HeaderName.kt), in common code:

```kotlin
@JvmInline
value class HeaderName(val text: String) {
    fun equals(other: HeaderName): Boolean = text.equals(other.text, ignoreCase = true)

    override fun hashCode(): Int {
        var hash = 0
        for (c in text) hash = 31 * hash + c.lowercaseChar().code
        return hash
    }
}
```

[`probe/test/HeaderNameTest.kt`](probe/test/HeaderNameTest.kt):

```kotlin
private val a = HeaderName("Content-Type")
private val b = HeaderName("content-type")

@Test fun equalsOperator() = assertTrue(a == b)
@Test fun whenBranch() = assertTrue(when (b) { a -> true; else -> false })
@Test fun inList() = assertTrue(b in listOf(a))
@Test fun inSet() = assertTrue(b in setOf(a))
@Test fun asAny() = assertTrue((a as Any) == (b as Any))
```

Run in this folder:

```
./kotlin test
```

## What happens

| Test | JVM | Wasm | macOS |
|---|---|---|---|
| `equalsOperator` | passes | passes | **fails** |
| `whenBranch` | passes | passes | **fails** |
| `inList` | passes | passes | passes |
| `inSet` | passes | passes | passes |
| `asAny` | passes | passes | passes |

The failures are assertion failures ("Expected value to be true"), not crashes. They are the same after
`./kotlin clean`. The debug log shows `-XXLanguage:+CustomEqualsInValueClasses` passed to the native compiler, and without
it the declaration does not compile ("member name 'equals' is reserved for future releases"), so the feature is on.

On the JVM, `a == b` compiles to `HeaderName.equals-impl0(String, String)`, which calls the custom `equals`, without
boxing.

The same with the 2.5.20-dev-9017 native compiler, on [`nightly/main.kt`](nightly/main.kt) (the same class without
`@JvmInline`, which native allows only in common sources):

```
kotlinc-native nightly/main.kt -o main -e probe.main -XXLanguage:+CustomEqualsInValueClasses && ./main.kexe
==      false
when    false
list    true
set     true
as Any  true
```

The nightly gives the same result with `inline value class` in place of `value class`.

## What I expected

All five comparisons true on every target, as on the JVM and Wasm. Otherwise, a compile error on native that the
feature is not supported there.

## With full value classes

Not the bug above, but found while checking it:

- Kotlin 2.5.0 with `-XXLanguage:+FullValueClasses` as well: the JVM passes all five; Wasm and macOS fail **all five**,
  boxed ones included.
- 2.5.20-dev-9017 refuses the combination (`-XXLanguage:+FullValueClasses` or `-Xfull-value-classes` with
  `CustomEqualsInValueClasses`): "member name 'equals' is reserved for future releases", on the JVM and on native. That
  looks intended; if so, 2.5.0 should refuse it too rather than compile it to wrong answers.

## Not checked

- Other native targets (iOS, Linux). The comparison is lowered by the shared native backend, so I expect the same.
- `wasmWasi` and Kotlin/JS.
- Wasm with the 2.5.20 nightly: the Kotlin Toolchain could not resolve the nightly compiler, so the nightly was run
  only as JVM and macOS programs with the raw compilers.
