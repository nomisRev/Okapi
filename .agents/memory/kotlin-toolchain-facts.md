---
name: kotlin-toolchain-facts
description: Measured facts about Kotlin Toolchain 0.15.0 and Kotlin 2.5.0 inference that typed-http depends on
metadata:
  type: project
---

Kotlin Toolchain 0.15.0:

- **Compiler plugins.** `settings.kotlin.compilerPlugins` takes `id`, `dependency` and `options`, and no local module. A plugin of the same project is loaded with `freeCompilerArgs: ["-Xplugin=build/artifacts/CompiledJvmArtifact/<module>jvm/kotlin-output,build/artifacts/CompiledJvmArtifact/<module>jvm/resources-output"]`, plus a `compile-only` dependency on the plugin module. The paths are read from the directory the build starts in.
- **wasmJs tests.** Those of a `kmp/lib` run in headless Chrome, where no socket can listen and there is no `process`. A Wasm server engine is tested through a function given in place of `fetch`.
- **Wasm apps.** A `wasm-js/app` module builds to `build/tasks/_<module>_buildWasmJsAppWasmJsDebug/<module>.mjs`, which `node` and `deno run` start. That is how `http-fetch-live` runs the engine suite over a real socket.
- **Shared test suites.** An abstract test class in the `src` of another module has its inherited `@Test` functions run on the JVM and on wasmJs.
- **Commas in test names.** Kotlin/Native refuses a `,` in a backticked name. Only the macOS test build fails, so run all platforms after adding tests.
- **`MisuseTest` snippets.** `examples/example/test/MisuseTest.kt` compiles them with `K2JVMCompiler`, without the module's flags: no collection literals and no bracket destructuring. A `$` in a snippet is interpolated by the outer raw string.

Kotlin 2.5.0 inference:

- **A value with a context fails inside `either { }`.** A value of type `suspend context(Raise<E>) (I) -> O`, called inside `either { }` and not as its last statement, fails with "cannot infer type for type parameter 'Error'". So a client stays `suspend Raise<E>.(I) -> O`, and an extension `invoke` with `context(raise: Raise<E>)` makes it callable from a context.
- **Two arguments that share an inferred error type** both need the `Raise<E>` receiver. A plain value, or a `() -> E`, fixes `E` before the other lambda is read.

Related: [[typed-http-dev-loop]], [[value-classes-and-2-5-features]].
