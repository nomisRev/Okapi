---
name: typed-http-dev-loop
description: Measured build/test timings in typed-http, where tack really lives, and which code tools answer there; the commands are in the repo's AGENTS.md
metadata:
  type: project
---

**Commands.** These are in the repo's `AGENTS.md` (2026-12-20); `CLAUDE.md` is a symlink to it. Don't repeat them here.

**Timings** (2026-12-20, warm caches):

- Full `./kotlin test` (every module on JVM, Wasm and macOS): 7–26 s.
- `tack test all` (every module on its default platform): 14 s.
- `-m http -p jvm`: about 7 s.

**tack lives in `~/Developer/agent-tools-for-kotlin`.** That is the GitHub repo `nomisRev/agent-tools-for-kotlin`, and `~/.local/bin/tack` links to it. `~/Developer/tack` is an older local copy (6 commits, no remote). Do not change that one.

**`tack test` and kotlin-test.** On 2026-12-20 I made `tack test` read kotlin-test output: it writes the result block from the runner's Started/Passed/Failed lines. I also made a multiplatform module without the JVM run on its first platform. This is commit `6b75348` in agent-tools-for-kotlin; 104 cases of `verification/test-runner` pass.

**A flaky case in `H2specTest`** (2026-12-22). In two of four full `./kotlin test` runs, h2spec's `5.1/6` passed, once over h2c and once over TLS, and the test failed because `KNOWN` expects it to fail. Nothing in `http-netty` had changed, and the test passed alone. When a full run fails on `expected: <[… 5.1/6 …]>` only, it is this, not your change: run again, and tell Simon. Not repaired: the list says "a change here is a change in what the server does". My guess, not measured: load, since `kmp-jwt` now also runs its tests in the iOS simulator. The full run takes about 80 s since then. `tack test` printed `ALL: ok` for a module whose `./kotlin test` ended with 1 (tvOS and watchOS test programs that abort), so trust the status of `./kotlin test` for a platform that is new.

**IDE CLI.** It cannot import a Kotlin Toolchain project ("noBuildSystemFound"). Its search commands work; `usages` and `diagnostics` do not. IntelliJ imports the project, and `tack ij` reaches it once it has been opened with `idea ~/Developer/typed-http`.

**Why:** in the session of 2026-12-18 to 2026-12-20, almost all of the waste was context: 22 auto-compactions, about 2.2M characters of `cat`/`sed`/`grep` output, whole-file rewrites, and 33 digs through jars. Build time was not the problem.

**How to apply:** start in `~/Developer/typed-http`, work on one topic per session, and follow `AGENTS.md`.
- `build/test.log` is shared: another session's `./kotlin test >build/test.log` overwrites it while yours runs (2026-12-22, a status 1 that could not be read). Write the log of a full run to the scratchpad.
