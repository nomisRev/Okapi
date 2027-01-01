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

**The flaky case in `H2specTest` is repaired** (2026-12-22). h2spec's `5.1/6` sends a second HEADERS frame on a stream and does not wait for the response (`http2/5_1_stream_states.go` of v2.6.0). Netty answers STREAM_CLOSED once the response is out, which passes, and PROTOCOL_ERROR before, which fails: under the load of a full run the response won. Measured with the frame client of `Http2Test`, not guessed. The test no longer judges that check (`EITHER`), and `Http2Test` has both orders. My first guess, "load", named the trigger and not the cause, and the note in `tools/review/upstream-issues/netty` said "answers the request again", which was wrong: probe with frames before writing what a server does. `tack test` printed `ALL: ok` for a module whose `./kotlin test` ended with 1 (tvOS and watchOS test programs that abort), so trust the status of `./kotlin test` for a platform that is new.

**IDE CLI.** It cannot import a Kotlin Toolchain project ("noBuildSystemFound"). Its search commands work; `usages` and `diagnostics` do not. IntelliJ imports the project, and `tack ij` reaches it once it has been opened with `idea ~/Developer/typed-http`.

**Why:** in the session of 2026-12-18 to 2026-12-20, almost all of the waste was context: 22 auto-compactions, about 2.2M characters of `cat`/`sed`/`grep` output, whole-file rewrites, and 33 digs through jars. Build time was not the problem.

**How to apply:** start in `~/Developer/typed-http`, work on one topic per session, and follow `AGENTS.md`.
- `build/test.log` is shared: another session's `./kotlin test >build/test.log` overwrites it while yours runs (2026-12-22, a status 1 that could not be read). Write the log of a full run to the scratchpad.
