# typed-http

An HTTP endpoint described once, as a value, for server and client. Kotlin 2.5.0 on Kotlin
Toolchain 0.15.0, errors with Arrow's `Raise`, on JVM, Wasm and macOS. [PLAN.md](PLAN.md) gives the direction.
Keep proposals, decisions, dependencies and progress in [GitHub Issues](https://github.com/nomisRev/Okapi/issues).
Link prototype branches from their issues. Document shipped behavior in `docs/` or KDoc
and measurements in `benchmarks/`. Check the current design before using a historical example.
For design comparisons see the [framework index](tools/review/research-frameworks/README.md).
Keep upstream reproductions in [tools/review/upstream-issues/](tools/review/upstream-issues/).

Use module names on the command line and paths from `project.yaml` in the tree.
`http` describes endpoints. `engines/` holds the servers, clients, shared engine
tests and live runners. Their contract is in `docs/engines.md`. The WASI adapter
is in `engines/http-wasi` and its bindings, examples and host tests are in `wasi/`.

`kmp-jwt` verifies tokens independently of HTTP. `auth/` holds issuer key retrieval,
OAuth 2 and OpenID Connect. Cache and compression adapters live in `cache/` and
`compression/`. `compiler/` holds the KSP generator and FIR checker.
In `documentations/`, `http-openapi` and `http-asyncapi` share endpoint metadata,
security schemes and payload schemas through `http-api-description`.

`examples/` includes the API, Compose HTML demo and compiled documentation samples.
See [benchmarks](benchmarks/README.md) for measurements and [HttpArena](benchmarks/arena/README.md)
for Docker comparisons. Shared test infrastructure lives in `tools/verification/`.

`.agents/memory/` holds what agents learned in earlier sessions: Simon's decisions, the designs he
rejected, how to ask him. `MEMORY.md` indexes it; open a note when it applies. Claude Code's
memory for this project is a link to it, so a new note is a change to review and commit.

## Build and test

- Fresh checkout, Air, or CI: `scripts/ci/test.sh linux` runs JVM (Docker required),
  browser and web-runtime suites. `scripts/ci/test.sh native` runs the macOS ARM64
  gate; `scripts/ci/test.sh all` runs the full developer suite. Setup: `docs/cloud-ci.md`.
- `tack test <module>[,<module>|all] [Suite] [part of a name] [-p jvm|wasmJs|macosArm64]`: one
  line per module that passes, and for a failure its message and `file:line`.
- `tack build <module> -p <platform>`: compile only, errors as `file:line:column`.
- Before a commit, every platform: `./kotlin test >build/test.log 2>&1; echo $?`. Open the log
  only when the status is not 0.
- By hand, on the JVM (issue 42): `scripts/fuzz.sh [seconds]` runs Jazzer on the laws of the text of URLs, and
  `scripts/mutate.sh [classes]` runs PIT; its report is `build/mutate/index.html`.
- `engines/http-netty/test/H2specTest.kt` runs h2spec in Docker, and fails when Docker is not running.
- `auth/http-oidc-tests/test/KeycloakTest.kt` runs `http-oauth` and `http-oidc` against Keycloak in Docker, and fails without it as well.
- `examples/example/test/MisuseTest.kt` asserts what the compiler says about wrong code;
  `MISUSE_PRINT=1` prints it. Its snippets compile with `CompanionBlocks` alone, which every user of `http` needs, and without the module's other flags.
- No `,` in a test name: Kotlin/Native refuses it.

## Reading code

- Outline with `ide file-symbols --file <path>`, then read only the lines needed. Read a whole
  file only when it is under about 150 lines.
- Find with `ide locate "<question>"`, `ide search --query <text>` and `ide find-files --query <name>`.
  `ide usages` and `ide diagnostics` do not work here: IDE CLI cannot import a Toolchain project.
- With IntelliJ open (`idea .`): `tack ij callers <function>`, `tack ij info <file>:<line>:<name>`
  and `tack ij problems <file>...`.
- A library's API: `tack dep find <name> -m <module>`, never the caches or jars.

## Working here

- Others edit this tree at the same time, tests included. Re-read a region before editing it,
  keep edits small, and never revert a change you did not make.
- Commit tested work in small commits. Never push.
- No `Either` as a value in library code: raise, `recover({ }) { }`, `inline`.
- An endpoint is described with values and functions, never annotations.
- Use enums for closed sets and single-field `@JvmInline` value classes for open domain primitives.
  Validate in `init` or normalize through a companion factory with a private constructor.
  Engines check `valid(...)` before constructing a value from the wire.
- A list or a set is written `[a, b]`. A set, an array and numbers other than `Int` always have their type written out:
  `val x: Set<String> = ["a"]`, `val y: List<Byte> = [0]`. Without it, `["a"]` is a `List` and `[0]` a `List<Int>`, without an error.
- A list or a set that is only built up is `buildList { }` or `buildSet { }`. `mutableListOf` is fine for one that is read or shared while it fills.
- A pair or an index is taken apart with `[a, b]`; `(a, b)` reads properties by name.
- A behaviour that a standard decides follows it, cites the section next to the code (`RFC 9110, 15.5.1`),
  and has a row in `docs/standards.md`. A departure on purpose goes under its "Departures".
- A choice Simon has not made does not stop the work: take the simplest option that can be
  changed later, list it in the reply as a choice to review, and say why in the commit message.
  Ask only when the answer changes what to build next, with the code of each option.
