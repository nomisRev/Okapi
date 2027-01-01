# 13. Shapes that `http-ksp` and `http-checker` get wrong

The review of 2026-12-20 found these with a probe in `examples/example/test` on the JVM. Unless an item says otherwise, the
failure is a compile error in the generated file, not a message at the user's `@Parts` or `@Cases`.

## `http-ksp` (`compiler/http-ksp/src/PartsProcessor.kt`)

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

## `http-checker` (`compiler/http-checker/src/CaptureChecks.kt`)

6. **A capture used once in each branch is "used more than once".**
   `{ id -> if (c) Parts.Pair(id, json()) else Parts.Pair(id, json()) }` is refused by the checker. The library accepts
   it when the checker cannot see the block. Fix: count the uses per branch.
7. **A capture name in a `const val` is not read,** so swapped captures are not reported:
   `Path.string(OWNER) / Path.string(NAME)` with `{ name, owner -> Parts.Branches(owner = owner, name = name) }`. The
   library then throws at run time, when the endpoint is created. Fix: follow a reference to a `const val` initializer.
8. **More than 16 `/` in a path** turns off the checks of names without a message. Read in the code. Raise the limit,
   or report that the path is too long to check.

## Done (2026-12-20)

Every item is fixed, item 5 included, after it was reproduced. Each has a test: items 1–5 in the new
`compiler/http-ksp/test/GeneratorTest.kt`, which runs the generator with KSP2 on a snippet and compiles what it wrote,
and items 6–8 in `examples/example/test/MisuseTest.kt`.

1. A generic sealed type under `@Cases` is refused at the type.
2. The generated body calls `record`, `oneOf` and `only` through imports, the class as `Record` and an object case
   as `Case0`, `Case1`…; types stay qualified. A parameter cannot be called and a case parameter starts with a
   small letter, so none hides them.
3. Refused at the class: an abstract class, an inner class, a constructor or a property that is not public or
   internal, and a subclass of a `@Cases` type that generated code cannot see. A `@JvmInline value class` has a test.
4. A `_` is doubled in a file name (`Signup_Created` writes `PartsOfSignup__Created.kt`), and the name of a record
   in messages is its qualified name without the package.
5. Reproduced: a property of a type that does not resolve crashed KSP with a `NullPointerException` in
   `render`, which hid the unresolved type. A class that does not `validate()` is deferred to the next round;
   one that never resolves gets nothing written, the compiler reports the type at the user's code, and `finish()`
   warns at the class: `@Parts wrote nothing for probe.Broken: the type of 'a' does not resolve.` (for `@Cases`,
   `'Wrong.a'`, the subclass and its property).
6. The uses of a capture are counted on the path through the block that uses it most: a branch of an `if` or a
   `when` is its subject, the conditions up to its own, and its result.
7. The name of a capture is read through a `const val` of the same module.
8. The limit is gone rather than raised or reported: it guarded against a cycle of properties, and the properties
   a path was read through now stop one. That needs no new message and leaves no path unchecked.

Choices to review:

- **2:** imports and aliases (`Record`, `Case0`) in place of the parameter names being changed: the names are what
  a caller writes, so they stay. An alternative is aliases that cannot look like a property, e.g. `__record`.
- **5:** a class that never resolves gets a warning, not an error, in the last round. The compiler already fails
  on the type and names it with its line; an error from KSP would stop the build before the compiler runs and hide
  that message.
- **8:** no limit, instead of a larger limit or a message that a path is too long to check.
- **The test of the generator** runs KSP 2.3.14 in the test of `http-ksp`, the version the build uses. A snippet
  is compiled with `CompanionBlocks` only, as in `MisuseTest`.
- **7:** only a `const val` of the module being compiled is followed; one of another module has no initializer to
  read, and its block is then only counted, as for a path of another module.

Seen on the way, and fixed: the object `SavedParts` that names the classes nested in `Saved` collided with a class
of the user named `SavedParts` in the same package (a redeclaration in both files). The generator now refuses it at
the nested class: `@Parts names the classes nested in Saved with a generated object 'SavedParts', and the package
has a class of that name. Rename that class.` No user code, doc or example writes the object's name: users write
`Parts.Saved.Created(…)`. Choice to review: the error, rather than a name that cannot clash. That needs a type the
generator does not declare in the user's package, e.g. `class Nested<T>` in `http` behind `Parts`, with
`val Parts.Companion.Saved: Parts.Nested<Saved>` and `fun Parts.Nested<Saved>.Created(…)`: no generated object at
all. A rarer name (`PartsOfSaved`) only makes the clash less likely.
