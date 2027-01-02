# Findings in Kotlin Toolchain 0.15.0

Found while adding platforms to `kmp-jwt` (issue 26). Nothing is filed: the draft is here to be reviewed first.
`kmp-jwt` works around the first by leaving tvOS and watchOS out of its platforms, which is all that it costs.

There is no project of its own here yet. Each was seen with `kmp-jwt` as it is, plus the platforms named, on macOS 27.2
(Apple silicon) with the tvOS 18.5 and watchOS 11.5 simulator runtimes installed.

| Finding | Seen |
|---|---|
| `./kotlin test` starts the test program of `tvosSimulatorArm64` and of `watchosSimulatorArm64` on the Mac itself, not in a simulator. The module compiles and links for both. The iOS simulator is used as expected: the 20 tests of `kmp-jwt` pass on `iosSimulatorArm64`. | `dyld[…]: DYLD_ROOT_PATH not set for simulator program`, then `ERROR: Kotlin/Native TVOS_SIMULATOR_ARM64 tests failed for module 'kmp-jwt' with exit code 134 (terminated by SIGABRT)`. The same for `WATCHOS_SIMULATOR_ARM64`. |
| `./kotlin test` also starts the test program of a device: `tvosArm64` and `watchosDeviceArm64`. `iosArm64` is skipped. | `ERROR: Kotlin/Native TVOS_ARM64 tests failed for module 'kmp-jwt' with exit code 137 (terminated by SIGKILL)`. The same for `WATCHOS_DEVICE_ARM64`. |
| No tests run for `js`: `./kotlin test -m kmp-jwt -p js` ends with `ERROR: No test tasks were found for platforms: JS`. A run of all platforms passes without saying that `js` was compiled only. | The module compiles for `js`. |

To see the first two, add `tvosArm64`, `tvosSimulatorArm64`, `watchosDeviceArm64` and `watchosSimulatorArm64` to the
platforms of `kmp-jwt/module.yaml` and run `./kotlin test -m kmp-jwt`.

[KTC-5607](https://youtrack.jetbrains.com/issue/KTC-5607) tracks the diagnostic for
JS tests. [KTC-4649](https://youtrack.jetbrains.com/issue/KTC-4649) limited WASI
support to compilation and linking. Run `node scripts/test-web.mjs` separately
from `./kotlin test` for both targets. [Issue 58](https://github.com/nomisRev/Okapi/issues/58)
describes the plugin limitation.

[Same-module KSP visibility](ksp-common/README.md) has a standalone JVM and
WasmJS reproducer with a common-source control.
