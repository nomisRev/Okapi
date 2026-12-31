# Okapi history import — published

All **573 captured commits** now have a historical assignment. There are **92 uniquely numbered local work items**, including **21 newly drafted historical issues**. No tentative matches, unassigned commits or ambiguous numeric references remain in the reviewed mapping. The 92 issues are now published to Okapi; the import files are retained here as a versioned audit archive.

## Publication

Published and read back: **92 issues, 27 open and 65 closed**, with four supporting comments. See the [GitHub issue index](published.md) and [machine-readable publication record](publication.json).

Issue relationships use their assigned GitHub numbers. Full commit hashes and URLs are preserved; their captured code history has been pushed on main and the preserved experimental branches. The reviewed manifest remains a frozen input; publication.json records actual GitHub IDs and verification hashes.

`python3 -B history-import/publish.py --verify` performs a read-only remote verification. The publisher records progress and reconciles stable markers before resuming; it does not push code. Two Unicode escape examples were expressed as code-point notation to avoid GitHub creation-time text substitutions.

## Review entry points

- **[Final titles and proposed states](titles-and-states.md): 27 open, 65 closed, with a reason for every state.**
- [Independent review](independent-review.md) and [changes adopted from it](review-response.md).
- [New historical issue drafts](proposed-work-items.md): scopes, proposed dispositions and complete commit lists for the 21 missing work items.
- [All issues and their evidence](issues.md): primary commits and secondary documentary references for every local issue.
- [Complete commit mapping](commits.md): one primary work item per commit, with other references retained separately.
- [Mapping decisions](mapping-decisions.md): resolved tentative/unassigned entries and corrected direct associations.
- [Resolved gaps and publication boundaries](gaps.md).
- [Final machine-readable manifest](manifest.json).

The former “E2 interpreters” draft is now **[Explore typed errors and secured endpoint handlers](drafts/85-typed-errors-secured-handlers.md)**. “E2” was the application plan's shorthand for its secured-contracts step. It remains in original commit titles and the stable import marker for provenance, not in the issue title.

The four original review examples remain: [open methods](drafts/01-method-open.md), [reversed header stripping](drafts/05-header-stripping-reversed.md), [accepted second capture parse](drafts/15-around-documented-cost.md), and [open application plan](drafts/69-http-app-open.md). Together with the new drafts there are 25 issue bodies to review.

## Numbering corrections

| Previous source | Canonical local issue | Action |
| --- | --- | --- |
| `26-jwt-without-http.md` | 26 | Preserved; its review is an attachment |
| `26-http-revalidation.md` | 70 | Renamed to `issues/70-http-revalidation.md`; current links updated |
| `65-client-cache.md` | 65 | Preserved |
| `65-conditional-responses.md` | 71 | Renamed to `issues/71-conditional-responses.md` and heading corrected |
| HTTP/2 initially called 22 | 23 | Historical reference corrected in mapping; Cloudflare remains 22 |
| Missing historical work | 72–92 | Draft numbers reserved within this review package |

These are local numbers, not GitHub numbers. Original source identities and historical texts remain unchanged in the archival snapshot; [aliases.json](aliases.json) maps renamed sources. Do not rewrite original commit messages or treat attachment prefixes as separate issues.

## How the mapping was resolved

Each commit has a primary historical owner. Explicit references and edited issue documents are retained as secondary documentary associations when they are not the actual subject of the work. For example, JS/WASI contract work belongs to issue 58 even when its commit also edited a WebSocket issue. Coroutine lifetime and allocation experiments have their own work item rather than being swept into streaming limits.

The editorial decisions use recorded subjects, commit bodies, changed paths and relevant issue scopes. They establish historical association; they do not independently certify the implementation or its tests. Reversals, accepted trade-offs, prototypes and branch-only work have distinct dispositions in the drafts. A closed historical checkpoint does not close related open plans.

The original inventory is preserved in [inventory-snapshot.json](inventory-snapshot.json), including the exact issue text/digests and the first-pass candidate suggestions. Its candidate labels are superseded by [assignments.json](assignments.json). New issue scopes and draft metadata are in [new-work-items.json](new-work-items.json).

## Scope and evidence boundaries

Main is pinned to `a93d4c0cf25364304816aa3aa4e4f84279728a48`: 545 reachable commits. The other 28 commits are on captured experimental/remote refs, including the independent README root. Later concurrent commits are outside this import snapshot and must receive explicit assignments in a subsequent update.

Okapi had zero issues when checked on 2026-12-30. Its only SSH-advertised branch was main at `f236909c1fcd28895219e814981ec87186160c8a`, a one-line README root with no common ancestor with the captured local main. The original snapshot recorded that pre-publication state. The captured history is now published; the former main is preserved as `archive/initial-main`. No merge, force push or publication is performed by the validator or renderer.

Three source documents were modified and eleven untracked at capture. Their exact text is archived; their uncommitted changes do not have committed-source permalinks. The two renames and three link updates made for this import are additional local changes. No other ongoing source work was changed.

Historical test statements are attributed to recorded evidence. No historical CI logs were recovered and no application tests were rerun. Raw commit metadata can include session links; it is retained locally for audit and is not copied into issue bodies wholesale.

## Regeneration and checks

Run `python3 history-import/build_inventory.py` to render from the pinned snapshot, explicit assignments, aliases, title/state proposals and curated issue scopes. It makes no network calls, reads no moving Git refs and fails if a captured commit lacks an assignment. The former keyword-based classifier is no longer used.

Run `python3 history-import/validate.py` to verify coverage, primary/secondary references, canonical numbering, preserved source hashes, draft markers, commit identities, source renames and local Markdown links. Validation also checks that regeneration is deterministic and refuses missing or duplicate assignments.

## Pre-publication review record

Review the issue bodies and dispositions, decide how the local code history reaches Okapi, then reconcile stable markers against live GitHub issues again. Replace local-number references with actual GitHub issue links when publishing. Open plans and experimental checkpoints remain open; historical completed/reversed/accepted-decision items may close after review. The approved publication is complete; the reviewed evidence and this guidance remain as the pre-publication record.

## Tooling note

IDE CLI text search failed while opening its host log. Git metadata and local file reads supplied the evidence instead. A support archive for JetBrains is available at `/Users/simonvergauwen/Library/Application Support/idecli/support-dumps/idecli-support-20261230-092636.zip`.

## Factory cutover archive — 2026-12-31

The frozen manifest, commit assignments and publication receipts are unchanged. The source issue documents and numbering corrections are now versioned with the archive. `source-evidence/night-tide-readme.txt` preserves the renumbered prototype link independently of that prototype’s future integration. The validator also checks the live prototype README whenever it exists.

Historical OAuth reviews from the retired worktree are preserved as [round 1](reviews/OAUTH_REVIEW.md) and [round 2](reviews/OAUTH_REVIEW2.md). They describe their stated old revisions; their hold recommendations are not new findings about current main.

The tested CI/JWT baseline `089548b` was published to main during the factory cutover. Subsequent commits remain outside the original 573-commit import snapshot and need their own work-item links.
