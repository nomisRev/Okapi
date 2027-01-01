# Independent review of the Okapi history import

Reviewed locally on 2026-12-30 by a separate agent, before publication. This review did not author the mapping or the original drafts and changed no existing import artifacts. It covers the pinned history at `a93d4c0cf25364304816aa3aa4e4f84279728a48`; it does not certify current code or historical test results.

## Verdict

**Proceed with this direction, with the status corrections below.** GitHub Issues can serve as a useful account of decisions and delivered work. Ninety-two historical work items for 573 captured commits is reasonable: the scope is neither one issue per commit nor a handful of opaque buckets. Keep the 92 identities; there is no evidence-based reason to merge or split them merely to reach a different count.

The archive must remain distinguishable from the factory's execution queue. An open issue means work or a decision remains; it does not mean an agent is authorized to implement it. A closed experiment means its investigation was recorded, not that its proposed code shipped.

## Findings

### Medium: several completed research records are open only because production adoption is separate

New items 76, 86, 87 and 88 describe completed comparisons/prototypes and contain no bounded next task. Their production work is already represented by other issues. Keeping all of them open creates duplicate, indefinite adoption obligations. It is also inconsistent with closing item 91 once research notes are recorded.

Recommended states:

| Local | Recommended state | Reason and continuation |
| --- | --- | --- |
| 76 — portable application hosting and observations | **Closed: research recorded** | The prototype progression is documented. Production application, lifecycle and telemetry work remains in 30–34 and 69. |
| 80 — coroutine context and exchange costs | **Open: parked decision** | Branch-only optimizations still need an explicit accept/reject decision. Record that next decision; do not make this a generic instruction to optimize. |
| 84 — event-controlled tests | **Open: decision required** | The captured commit explicitly retains the original tests and names prototype choices for review before migration to main. |
| 85 — typed errors and secured handlers | **Open: design decision** | The active secured-handler contract and its migration remain unresolved under 69. The revised descriptive title is appropriate. |
| 86 — endpoint descriptions and generated clients | **Closed: comparison recorded** | The comparative prototypes have a documented result. Continuing API design is represented by 69 and 85. |
| 87 — conditional reads and atomic updates | **Closed: examples recorded** | The examples and comparisons exist. The production conditional-response decision remains open in 71. |
| 88 — coordinated issuer-key refresh | **Closed: research recorded** | These are explicitly disposable/shared-store experiments. Production coordination remains an open choice in 26 and 22; a distributed integration is not implicitly approved. |

An explicit choice to continue one of these investigations could reopen it later. None of these recommendations claims that research code is production-ready.

### Medium: the source issues need explicit proposed states, not inherited placeholders

At the start of this review, the manifest's existing 71 work items all said “Preserve source disposition; assignment alone does not close work.” That is appropriately cautious for mapping, but insufficient for the requested pre-publication decision. The final title/state proposal must be a complete persisted list, with a reason where a roadmap checkbox and the issue text disagree.

Specific cases verified against the source documents:

- **23: close the HTTP/2 delivery.** Its opening says the Netty server/client, delegated clients and Node server are built. HTTP/3 being next must not keep an issue titled HTTP/2 perpetually open.
- **22: keep open.** Its source calls it a proposal awaiting a decision, and the import distinguishes Cloudflare branch work from main. Do not equate branch existence with accepted integration.
- **26: keep open under its current broad scope.** The split is built, but the document explicitly retains choices under “Still open.” A future split into a closed extraction milestone and a smaller follow-up is possible, but not necessary for this import.
- **40: keep open.** Part 1 is decided; path patterns remain open.
- **43: keep open.** The document has an explicit “Open” list covering guide content and reference tooling. Delivering Dokka alone does not close that broader list.
- **44: close the chosen implementation.** Requiring claims and step-up are described as built; asking with plain text is a deliberate design decision, not an unfinished typed API.
- **56: close the research record.** It explicitly points to the resulting behavior in 46, 54, 55 and 52. This is not a new umbrella implementation backlog.
- **71: keep open.** The source explicitly says “Open” and carries decisions and acceptance tests. Delivered conditional endpoints/cache work in 65 and 70 should not silently close its remaining design scope.

### Medium: closed historical checkpoints and rejected approaches need distinguishable outcomes

Items 5 and 83 were deliberately reversed; item 15 records acceptance of a cost. Their proposed closed state is correct, but titles/bodies must make those outcomes visible. Otherwise the historical issue list may suggest an absent feature needs to be restored. Keep a separate outcome such as superseded, reversed, accepted trade-off, delivered or research recorded; do not rely on the open/closed bit alone.

The current header-stripping and capture-parse example drafts do this well. Carry that convention into the final title/state catalog.

### Low: assignment completeness is an indexing property, not independent validation

The manifest covers all 573 captured commits exactly once as primary assignments. The validation checks are useful, but they establish consistency of the index, not semantic correctness of every historical reconstruction or passing tests. The README and drafts already state this limit; retain it when presenting the import.

Spot checks support the editorial direction:

- `34481ad` belongs primarily to 65, with 26 and 70 retained as references.
- `54fc65c` belongs to 70, rather than being swallowed by JWT issue 26.
- `3b68dab` and `bc24256` belong to JS/WASI issue 58 despite edits to WebSocket issue documents.
- `9ae139d` and `8c570c6` are planning records in 72, with the individual issue references preserved.
- `f236909` remains a separate remote-root event, not a local-main implementation.
- `d6fb770` is mapped with the earlier memory-limit work under the explicitly reversed item 83.

I did not inspect every implementation diff or rerun application tests. The review should not be described as a full independent verification of all 573 semantic assignments.

## Names and grouping

The new title **“Explore typed errors and secured endpoint handlers”** is substantially better than “E2 interpreters.” “E2” belongs only in original-source provenance. The source issue titles can be normalized into plain descriptions before publication; do not prefix every public title with local numbers that GitHub may assign differently.

Broad historical items 72 and 82 are acceptable as archive entries: 72 is a repository-development ledger; 82 identifies the three specific Netty changes in its body. They would be poor future implementation tasks, but this import is accounting for completed work. The separate JSON Schema and AsyncAPI items 77/78 are useful, as are the separate conditional-feature, example and caching records.

## Publication boundary

The alias strategy is sound: preserve JWT as 26 and client caching as 65; move the distinct revalidation and conditional-response documents to 70 and 71; preserve original paths as historical identities. Do not assume these become matching GitHub numbers.

No issue should become factory-ready merely because it was imported open. Keep parked research, design decisions and executable implementation tasks distinct. The code-history publication problem remains independent: the observed remote main is a separate README root, so proposed historical commit links cannot yet serve as reachable remote evidence. Nothing in this review authorizes a push, merge, issue publication or upstream report.

## Evidence examined

Reviewed the import README, assignments, manifest, all 21 curated new work-item scopes, representative drafts, source documents 9, 22, 23, 26, 35, 37, 40, 43, 44, 55–58, 65, 70 and 71, and overview text for the relevant application, endpoint, conditional and coroutine experiments. Dependency reproduction technical details were outside this organizational review.

## Follow-up check of the final proposal

Reviewed `proposal.json` after the parent applied the recommendations: **27 open, 65 closed**, all 92 identities present and all marked `factory_ready: false`. The proposal closes 76/86/87/88 as research checkpoints, keeps 80/84/85 as explicit decisions, and distinguishes reversed records. These changes address the findings above.

The revised closed title for 9, “Record Cloudflare request-context and binding research,” is appropriate because its findings-only scope is complete and continuation stays open in 22. Item 45 correctly remains open: its source explicitly says the route-shape problem still needs fixing, despite an issue-creation commit whose subject could be mistaken for implementation. The narrowed title for 58 closes the JS/WASI contract milestone without implying that every experimental WASI follow-up is delivered.

No additional blocker was found for presenting this local title/state proposal to Simon. Publication still needs his review and a decision about reachable code history. The catalog is an organizational recommendation, not an independent code audit.
