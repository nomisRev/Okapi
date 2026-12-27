# Consume Kotlin Toolchain publications with Gradle

On macOS arm64, run `python3 -B experiments/wasi-gradle-consumer/test.py`
from the repository root. Use JDK 21 or 25, host Cargo, Python 3.9 or later
and curl. The driver downloads Gradle 9.8.1 and checks its SHA-256 digest.
Publishing the full `http` module also builds its macOS target.

The [driver](test.py) publishes the four HTTP libraries to a temporary Maven
repository and copies the [same application](../wasi-http-consumer/app/src/Main.kt)
into a separate Gradle project outside this checkout. Only that repository
can supply the `local.typedhttp` group. The [build](build.gradle.kts) declares
`local.typedhttp:http-wasi:0.0.1` and uses Kotlin Multiplatform 2.5.0.
It checks that the compile and runtime classpaths both select the WASI
variants of `http-wasi`, `http`, `wasi-dispatcher` and `wasi-bindings`.

The application declares `val app` in package `impl`. Gradle's
`generateWasiEntry` task runs the [shared generator](../../tools/wasi-package/entrypoint.py)
before compilation and registers `build/generated/wasi-http` as a source
directory for `wasmWasiMain`. A clean build regenerates the ABI entry point.

Gradle first links the core Wasm module with a fresh Gradle user home.
The driver then removes only the transitive `wasi-bindings` KLIB and
requires an offline resolution failure naming that artifact. It restores
the KLIB and runs a clean offline build with the Gradle build cache disabled.
Gradle's offline mode applies to those two invocations. Provisioning the
tools and other dependencies still needs network access.

The repository's [component tools](../../tools/wasi-package/component.py)
embed the HTTP world and validate the component. Wasmtime serves the same
suspended request as the Toolchain consumer. The driver saves the tested
component at `build/wasi-http/gradle-consumer.wasm`.
