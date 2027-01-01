# Air cloud and required CI tests

Start from a committed checkout, not a copy of a developer's working tree:

```sh
git clone git@github.com:nomisRev/Okapi.git
cd Okapi
# Until merged, check out the ci/air-bootstrap setup branch.
scripts/ci/test.sh linux
```

The bootstrap supports Linux x86_64 and Apple Silicon macOS. It needs Python 3,
`tar`, `unzip`, and outbound HTTPS. Linux needs the Chrome shared libraries listed
in `.air/cloud/startup.sh`. JVM integration tests need a working Docker daemon;
macOS native compilation needs Xcode command-line tools. No developer-local
`tack`, IDE installation, credentials, or unpublished sibling checkout is needed.

`scripts/ci/tools.lock.json` pins Node, Bun, Deno, Temurin JDK 25, and Chrome for
Testing archives by URL and SHA-256. `scripts/ci/bootstrap.py` installs them under
`~/.cache/okapi-tools` (`OKAPI_TOOLS_DIR` overrides it). It reuses complete installs,
repairs missing executables, and writes `build/ci/env.sh` for this checkout.
Run `. build/ci/env.sh` to use these tools interactively. The checked-in `kotlin`
wrapper separately pins Toolchain 0.15.0 and verifies its checksum; module files
select Kotlin 2.5.0. Caches are an optimization, not a prerequisite.

This is a repeatable bootstrap, not a hermetic build: Air's managed image,
GitHub's OS images, system packages, Maven/npm downloads, container tags and
Toolchain-managed dependencies remain external inputs. Updating an archive
requires updating both its URL and checksum and running the affected suites.

Successful pushes to `main` warm Kotlin Toolchain's Maven and download caches
(`.m2.cache` and `download.cache` under the platform's JetBrains/Kotlin cache).
Keys include OS, architecture, suite, wrappers and manifests. A manifest change
can restore the same suite's earlier downloads. Docs and conformance reuse the
JVM cache. PRs only restore. Manual dispatch skips this cache for a cold test.
Project build outputs, local publications and isolated consumer homes stay out.

## Test contract

| Command | Coverage | Host requirements |
| --- | --- | --- |
| `scripts/ci/test.sh jvm` | Every JVM module, including compiler misuse, h2spec and Keycloak integration tests | Docker |
| `scripts/ci/test.sh browser` | Every wasmJs test module | Chrome |
| `scripts/ci/test.sh web` | Existing JS/WASI unit test driver and live Node/Bun/Deno contracts, including Deno HTTP/2 | Pinned runtimes |
| `scripts/ci/test.sh native` | Every macosArm64 test module | Apple Silicon macOS, Xcode |
| `scripts/ci/test.sh linux` | JVM, browser and web suites in sequence | Linux/Air with Docker |
| `scripts/ci/test.sh all` | Unfiltered `./kotlin test`, then web and live suites | Developer macOS with Docker |

The JVM and browser suites first require Chrome to render a smoke-test page with
its sandbox enabled. Startup failures retain stderr in `browser-startup.log`. On Linux hosts with
AppArmor user-namespace restrictions, `configure-browser.sh` uses sudo to install
and load `/etc/apparmor.d/okapi-chrome`, granting `userns` to the exact pinned
Chrome path. It leaves the global restriction and Chrome sandbox enabled. The
host must permit loading this profile; a managed container that cannot do so
needs its administrator to supply that capability. No `--no-sandbox` fallback
is used.
A command failure fails the suite, including a failed command piped to `tee`.
Logs go to `build/ci/logs`. Docker integrations are never skipped, and the web
driver rejects zero-test runs. The existing Docs, OpenAPI/AsyncAPI and WASI HTTP
workflows retain their specialized checks; this workflow does not replace them.
The native gate covers the project's required macosArm64 target, not every
additional platform declared by kmp-jwt.

## Selecting PR jobs

Pushes to `main` run all four test suites and each specialized workflow.
Pushes to `ci/**` and manual dispatch of Required tests run all four suites.
Docs, conformance and WASI also have their own manual dispatches.

For PRs, Required tests compares the merge commit with its base, counting a
rename as removal plus addition. It reads both module graphs, follows local
dependencies (including tests and KSP), and keeps explicit inputs for scripts,
published variants and staged WASI projects. A module registration change
includes the old and new targets. Global build changes, unclassified files or
an unreadable graph select everything. The planner still runs on docs-only PRs.
The **Required tests** check verifies the plan succeeded and each selected job
passed, including any specialized workflow selected on a PR. Only jobs omitted
by the plan may be skipped. Diagnostics are retained for seven days.

The WASI workflow distinguishes three kinds of work on PRs.

- A change to a root `wasmWasi` target runs `./kotlin build -p wasmWasi`.
- Inputs to the staged demo or contracts also select packaging, reproducibility,
  Windows and live runtime tests. The full build includes the root compilation.
- Publication inputs select the relevant [external consumers](https://github.com/nomisRev/Okapi/tree/main/experiments/wasi-gradle-consumer).
  Production sources in `http` exercise both archives. Those in `kmp-jwt`
  exercise the protected archive. Each archive is published twice on macOS
  and then consumed independently by Toolchain and Gradle. Test-only changes
  in these two modules skip publication. The demo still runs for changes to
  the two signing fixtures that it copies from `kmp-jwt/test`.

When adding a driver that reads files outside its module, update
`scripts/ci/selection/plan.py` and its tests. To replay a PR locally with
PyYAML 6.0.3 installed, check out its merge commit and run

```sh
python3 -m unittest discover -s scripts/ci/selection
PR_BASE=$(git rev-parse HEAD^1) GITHUB_OUTPUT=/dev/stdout python3 scripts/ci/selection/plan.py
```

## Activate in Air

1. In **Settings → Environments → New Environment → Configure Manually**, select
   `nomisRev/Okapi` and name the environment `Okapi`. Start with at least 4 CPUs
   and 16 GB RAM if available; adjust after measuring the first run.
2. Use the managed image and a Linux x86_64 VM. Set the startup timeout to 1800
   seconds for cold downloads. No application secrets or public ports are needed
   for this test setup. Repository access is supplied by Air's GitHub connection.
3. Permit the bootstrap and test dependency downloads: GitHub release assets,
   nodejs.org, storage.googleapis.com, JetBrains package/download services,
   Maven Central, npm, the OS package mirrors, Docker Hub and quay.io. These are
   starting points, not a verified exhaustive domain allowlist; review blocked
   destinations in the first startup/test logs if using restricted egress.
4. Start a task from the branch containing `.air/cloud/startup.sh`. Air runs it
   after checkout. It installs OS dependencies and the pinned tools, refreshes a
   single marked block in `~/.bashrc`, and checks Docker. It does not run the full
   test suite on every resume.
5. Run `scripts/ci/test.sh linux` in a fresh task and retain the logs. Start a
   second task or resume a snapshot and repeat to verify idempotence. Only then
   treat this Air configuration as validated. The shared test command bootstraps
   its own environment, so a failed startup cannot silently authorize testing
   with whatever tool versions happen to be on PATH.

Air currently supports only its managed cloud image; `.air/docker.json` is not a
replacement for this startup hook. Startup failure does not prevent an agent
from starting. A Docker client alone is insufficient: the daemon must support
Testcontainers, published ports and container-to-host connections. If the chosen
Air environment cannot provide those, JVM integration tests are blocked there;
use the Linux CI job as that gate, and resolve the Air capability with JetBrains
before calling the environment fully ready. Do not disable tests or Ryuk.

The repository setup has not itself created or activated an Air configuration.
It must also reach the selected remote branch before Air can use it.

References: [Air startup commands](https://www.jetbrains.com/help/air/startup-commands.html),
[Air images](https://www.jetbrains.com/help/air/environment-images.html),
[environment configuration](https://www.jetbrains.com/help/air/create-an-environment.html),
[GitHub runner architectures](https://docs.github.com/en/actions/reference/runners/github-hosted-runners).
