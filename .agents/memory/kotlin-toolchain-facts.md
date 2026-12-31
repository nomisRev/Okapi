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
- **`MisuseTest` snippets.** `example/test/MisuseTest.kt` compiles them with `K2JVMCompiler`, without the module's flags: no collection literals and no bracket destructuring. A `$` in a snippet is interpolated by the outer raw string.

Kotlin 2.5.0 inference:

- **A value with a context fails inside `either { }`.** A value of type `suspend context(Raise<E>) (I) -> O`, called inside `either { }` and not as its last statement, fails with "cannot infer type for type parameter 'Error'". So a client stays `suspend Raise<E>.(I) -> O`, and an extension `invoke` with `context(raise: Raise<E>)` makes it callable from a context.
- **Two arguments that share an inferred error type** both need the `Raise<E>` receiver. A plain value, or a `() -> E`, fixes `E` before the other lambda is read.

Measured on 2026-12-24, Kotlin 2.5.0 and Arrow 2.3.0, in a scratch project:

- **The type argument of a supertype is not inferred.** `object Api : Path({ "api" })` for `class Path<T>` is "One type argument expected for 'class Path<T> : Any'".
- **A nested `object` is made when it is first named.** A parent object that collects its nested objects has none before that, so a tree of objects cannot list its endpoints.
- **A top-level function with the name of a class, over `Part`s, resolves next to the constructor**: positional, named, and `json()` inferred. A wrong argument is then "Cannot infer type for type parameter 'T'" at `json()`; with one candidate (`Parts.UpdateUser`) it is "Argument type mismatch" at the argument.
- **A block type with contexts compiles and is called**: `suspend context(HttpClient, Clock) ApplicationScope.() -> Unit`, called as `context(http, clock) { app.block() }`.
- **Arrow.** `ResourceScope` is `@SubclassOptInRequired(AutoCloseImplementation::class)`: an interface of ours that extends it needs the opt-in, also with `by`. `Resource.allocate()` (`@DelicateCoroutinesApi`) gives the value and its release, and releases nothing when the acquisition fails halfway.
- **OpenTelemetry comes in pairs of versions.** `opentelemetry-instrumentation-api:2.34.0` is stable, and calls the `-alpha` `opentelemetry-api-incubator` of 1.68.0. With the SDK of 1.69.1 that is an `AbstractMethodError`; with the incubator forced to 1.69.1-alpha a `NoSuchMethodError`. Take the `io.opentelemetry` version that the instrumentation release was built for, as its BOM does.
- **The Toolchain did not bring a dependency that a POM asks for at `runtime` scope**: `opentelemetry-jdbc:2.34.0-alpha` needs `opentelemetry-instrumentation-api-incubator`, and without naming it the run ends in `NoClassDefFoundError`.
- **Under OpenTelemetry's Java agent the application leaves JDBC to the agent.** Its own `JdbcTelemetry.wrap(pool)` next to the agent is a `NoSuchMethodError` in `io.opentelemetry.javaagent.bootstrap.jdbc.DbInfo$Builder`. The agent is attached with `./kotlin run --jvm-args=-javaagent:<jar>`.
- **Small ones.** `traceparent` ends in `-03` with SDK 1.68.0, not `-01`. A `MeterRegistry` is no `AutoCloseable`. Hikari takes its meters out of the registry when the pool closes.

Related: [[typed-http-dev-loop]], [[value-classes-and-2-5-features]].
