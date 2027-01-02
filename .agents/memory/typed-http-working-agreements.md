---
name: typed-http-working-agreements
description: How to work in the typed-http repo with Simon - his concurrent edits, git, test names, upstream findings
metadata:
  type: feedback
---

- **He, or another session of his, edits the tree while I work**, tests included. Re-read a region before editing it, keep edits targeted, and never revert or "fix" a change of his in progress. Read `PLAN.md` and the relevant [GitHub issue](https://github.com/nomisRev/Okapi/issues) before a change in `src`.
  - Their changes land in a file that I changed too, between my diff and my `git add` (2026-12-21: `engines/http-netty/src/Server.kt` and `NettyServerTest.kt`, during the work on HTTP/2). So `git add <file>` commits their lines as mine. Stage my hunks alone, `git diff -U1 <file>`, keep my hunks, `git apply --cached --recount`, and read `git diff --cached` before every commit. Never `git stash`: it takes their changes away.
  - A full run in the tree tests their unfinished work with mine. To test mine alone: `git archive HEAD | tar -x` into the scratchpad, apply my diff, and run `./kotlin test` there. Build that diff from my hunks too.
- **The repo is in git since 2026-12-20, with no remote**: "Initialise it, and commit as you see fit". My reading: commit finished, tested work in small commits without asking each time, and never push.
- **Tests live with the type they test**, named as behaviours: "maybe put the relevant tests in Part test themselves". Keep commas out of test names, because Kotlin/Native refuses them.
- **Upstream findings stay local**: "please create small reproducers with an issue description separately in a subfolder. I need to manually review it". They go in `tools/review/upstream-issues/<library>/<n>-<finding>/` with an `ISSUE.md`. Nothing gets filed.
  - **Never file an issue in his name** (2026-12-22, on the OkHttp 304 note): "don't file the issue. Never file an issue in my name". No issue, comment, PR or report on another project's tracker, also when a finding is certain: I write it down here, and he decides.
- **A breaking change costs nothing for now** (2026-12-22, after I flagged `rsa: Set<Algorithm>` becoming `rsa: Algorithm` as the one breaking change to look at): "We don't care about breaking changes right now". My reading of "right now": until there is a release, and the repo has no remote yet. So change a signature when the better shape asks for it, keep no old overload or deprecation next to it, and do not list "it breaks callers" as a cost. The shape itself is still his to decide.

**Why:** his words, 2026-12-19, 2026-12-20 and 2026-12-22.
**How to apply:** before an edit, a commit, or anything that leaves the machine.
