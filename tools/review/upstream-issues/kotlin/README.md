# Findings in the Kotlin compiler 2.5.0

Found while designing the `Headers` type of [issue 3](https://github.com/nomisRev/Okapi/issues/3). The draft is here to be reviewed first:
nothing is filed. `typed-http` works around it by keeping header names as `String`, so it blocks nothing.

| Folder | Finding | Reproduced |
|---|---|---|
| [`1-custom-equals-ignored-on-native`](1-custom-equals-ignored-on-native/ISSUE.md) | With `CustomEqualsInValueClasses`, Kotlin/Native skips a value class's typed `equals` for `==` and `when` on unboxed values, and calls it when they are boxed. | Yes, on `macosArm64` with 2.5.0 and 2.5.20-dev-9017. JVM and Wasm are correct. |

The folder is a project of its own with the Kotlin Toolchain wrapper, and is not a module of `typed-http`. Run the
commands of its `ISSUE.md` inside the folder.
