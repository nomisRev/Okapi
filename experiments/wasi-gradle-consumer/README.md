# Consume Kotlin Toolchain publications with Gradle

On macOS arm64, run `python3 -B experiments/wasi-gradle-consumer/test.py`
from the repository root. Use JDK 21 or 25, host Cargo, Python 3.9 or later
and curl. The driver downloads Gradle 9.8.1 and checks its SHA-256 digest.
Publishing the full `http` module also builds its macOS target.

The [driver](test.py) asks Toolchain to export an example ZIP containing
the four HTTP libraries in a private Maven repository. It extracts the
[same application](../wasi-http-consumer/app/src/Main.kt) and repository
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
Gradle's offline mode applies to the missing-artifact checks and clean
link. Provisioning the tools and other dependencies still needs network access.
The crypto test also repeats component packaging with tool downloads
disabled and compares the resulting bytes.

The repository's [component tools](../../tools/wasi-package/component.py)
embed the HTTP world and validate the component. Wasmtime serves the same
suspended request as the Toolchain consumer. The driver saves the tested
component at `build/wasi-http/gradle-consumer.wasm`.

## Opt in to bearer verification

Run `python3 -B experiments/wasi-gradle-consumer/test.py --crypto` to test
the [protected application](../wasi-crypto-consumer/app/src/Main.kt).
The producer also needs the Rust `wasm32-wasip2` target. Node 22 or later
signs the test tokens. The driver saves the tested component at
`build/wasi-http/gradle-crypto-consumer.wasm`.

With `-Pcrypto=true` Gradle adds `kmp-jwt` and `wasi-crypto`. The latter
brings in `cryptography-provider-wasi`. The driver checks that removing
this transitive KLIB alone also breaks offline resolution. Both classpaths
must exclude `cryptography-provider-optimal`. The plain HTTP build rejects
any cryptography-kotlin dependency.

To package the application separately, extract the producer's
`build/wasi-http/wasi-example-crypto.zip` (`./kotlin do exportWasiCrypto`).
Both builds use `app/src/Main.kt` and the same isolated `repository/`.
From the extracted directory run

```sh
gradle -Pcrypto=true packageWasiCrypto
```

The task checks both classpaths, links the application and runs the
packaging tools from the add-on. Those tools compose its prebuilt crypto
backend and validate `build/wasi-http/gradle-crypto-consumer.wasm`. The
Gradle project needs Gradle 9.8.1, a JDK, Python and curl. Rust and Kotlin
Toolchain are only needed by the producer.

To check the exported ZIP on another host, place it in `build/wasi-http/`
and run `python -B experiments/wasi-gradle-consumer/test.py --prebuilt-crypto`.
This builds and serves the archive twice, first with its Toolchain wrapper
and then with a fresh Gradle project. The Linux and Windows consumer jobs
use the ZIP exported by macOS without publishing any libraries locally.

## Reuse a verified publication

CI runs two independent macOS jobs. Each Toolchain task publishes twice
to fresh repositories, compares the ZIPs byte for byte, and exercises an
external consumer. After success it saves the tested archive under
`build/wasi-http/verified/`. Gradle unpacks a new copy with a fresh user
home, so it can remove a dependency without affecting the Toolchain test.

```sh
./kotlin do testWasiConsumer
python3 -B experiments/wasi-gradle-consumer/test.py --verified plain

./kotlin do testWasiCryptoConsumer
python3 -B experiments/wasi-gradle-consumer/test.py --verified crypto
```

Run each pair together. The second command uses the existing ZIP even if
the sources have changed. The Linux and Windows jobs consume the protected
ZIP from the second pair. They can start as soon as the crypto job passes.
