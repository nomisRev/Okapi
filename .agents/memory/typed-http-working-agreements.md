---
name: typed-http-working-agreements
description: How to work in the typed-http repo with Simon - his concurrent edits, git, test names, upstream findings
metadata:
  type: feedback
---

- **He, or another session of his, edits the tree while I work**, tests included. Re-read a region before editing it, keep edits targeted, and never revert or "fix" a change of his in progress. Read `PLAN.md` and `issues/` before a change in `src`.
- **The repo is in git since 2026-12-20, with no remote**: "Initialise it, and commit as you see fit". My reading: commit finished, tested work in small commits without asking each time, and never push.
- **Tests live with the type they test**, named as behaviours: "maybe put the relevant tests in Part test themselves". Keep commas out of test names, because Kotlin/Native refuses them.
- **Upstream findings stay local**: "please create small reproducers with an issue description separately in a subfolder. I need to manually review it". They go in `upstream-issues/<library>/<n>-<finding>/` with an `ISSUE.md`. Nothing gets filed.

**Why:** his words, 2026-12-19 and 2026-12-20.
**How to apply:** before an edit, a commit, or anything that leaves the machine.
