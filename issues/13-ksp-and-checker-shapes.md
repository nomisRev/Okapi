# 13. Shapes that `http-ksp` and `http-checker` get wrong

The review of 2026-12-20 found these with a probe in `example/test` on the JVM. Unless an item says otherwise, the
failure is a compile error in the generated file, not a message at the user's `@Parts` or `@Cases`.

## `http-ksp` (`http-ksp/src/PartsProcessor.kt`)

1. **`@Cases` on a generic sealed type.** `sum()` checks the subclasses for type parameters, but not the sealed type
   itself: `One type argument expected for 'interface ProbeGeneric<out T>'`. Fix: refuse it with a message, as
   `record()` does.
2. **A parameter can hide what the generated code calls.** The parameters take the names of the properties, or of the
   subclasses lowercased:
   - a property `http`, or a subclass `Http`, hides the package `http`: `Unresolved reference 'record'`, `'oneOf'`, `'only'`;
   - a property named like the first segment of the user's package hides that package.

   Fix: call `http.*` and the user's class through aliased imports at the top of the generated file.
3. **Shapes that are not refused.** Each one fails in the generated file:
   - a private constructor;
   - an abstract class;
   - an inner class;
   - a `protected val` (the check looks only for `private`);
   - a private subclass of a `@Cases` type.

   A `@JvmInline value class` works. Fix: refuse each with a message at the annotation.
4. **Nested names joined with `_` can collide.** A top-level `Signup_Created` next to a nested `Signup.Created` crashes
   KSP with `FileAlreadyExistsException: …/PartsOfSignup_Created.kt`. And `replace('_', '.')` turns the record name of
   `User_Profile` into `User.Profile` in messages at run time (read in the code). Fix: escape `_` in `flat()`, and take
   the name from `qualifiedName` without the package.
5. **No `validate()` or deferral.** A property whose type another processor makes, or that does not resolve, probably
   reaches `qualifiedName!!` and crashes KSP, which hides the real error. Not reproduced.

## `http-checker` (`http-checker/src/CaptureChecks.kt`)

6. **A capture used once in each branch is "used more than once".**
   `{ id -> if (c) Parts.Pair(id, json()) else Parts.Pair(id, json()) }` is refused by the checker. The library accepts
   it when the checker cannot see the block. Fix: count the uses per branch.
7. **A capture name in a `const val` is not read,** so swapped captures are not reported:
   `Path.string(OWNER) / Path.string(NAME)` with `{ name, owner -> Parts.Branches(owner = owner, name = name) }`. The
   library then throws at run time, when the endpoint is created. Fix: follow a reference to a `const val` initializer.
8. **More than 16 `/` in a path** turns off the checks of names without a message. Read in the code. Raise the limit,
   or report that the path is too long to check.
