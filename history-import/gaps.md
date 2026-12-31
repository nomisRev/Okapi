# Resolved gaps and remaining publication boundaries

## Mapping is complete for the captured snapshot

All 573 commits have explicit historical assignments. No tentative matches, unassigned commits or unresolved numeric references remain. No current code behavior was inferred solely from an issue closure.

## Numbering corrections

- JWT retains 26; HTTP revalidation is 70. All ambiguous numeric 26 references in captured commit messages describe JWT work; the revalidation-specific commits map to 70 or the cache work in 65.
- Client caching retains 65; the uncommitted conditional-responses plan is 71.
- The original HTTP/2 reference to 22 in c6570b4 is assigned to 23, following fd55843. Cloudflare retains 22.
- Reviews and .diff files remain attachments to 15, 22, 26 and 35. They are not duplicate work items.
- Missing historical items use local numbers 72–92. These are review-package numbers, not reserved GitHub numbers.

## Uncommitted sources at capture

- `issues/30-server-app.md`: modified-at-snapshot.
- `issues/34-server-distributions.md`: modified-at-snapshot.
- `issues/35-oauth.md`: modified-at-snapshot.
- `issues/59-request-ids.md`: untracked-at-snapshot.
- `issues/60-trusted-proxies.md`: untracked-at-snapshot.
- `issues/61-access-logging.md`: untracked-at-snapshot.
- `issues/62-request-deadlines.md`: untracked-at-snapshot.
- `issues/63-rate-limits.md`: untracked-at-snapshot.
- `issues/64-concurrency-limits.md`: untracked-at-snapshot.
- `issues/71-conditional-responses.md`: untracked-at-snapshot.
- `issues/66-body-limits.md`: untracked-at-snapshot.
- `issues/67-unexpected-failures.md`: untracked-at-snapshot.
- `issues/68-client-resilience.md`: untracked-at-snapshot.
- `issues/69-http-app.md`: untracked-at-snapshot.

The renaming edits made for this import are additional uncommitted changes. Source text captured before those edits is preserved in inventory-snapshot.json.

## Work absent from snapshot main

- `4ae1040d5c` → local 22: Run Kotlin/Wasm HTTP handlers in Cloudflare Workers.
- `8032e4a54f` → local 22: Package a Kotlin Worker and exercise concurrent requests in local workerd.
- `85782ccded` → local 22: Run D1 queries, R2 transfers, queues and cron in Kotlin Workers.
- `956123aa73` → local 22: Try the four Worker bindings together in a Kotlin poster studio.
- `47ce8603f1` → local 22: Abort R2 uploads cancelled during creation and grow part buffers on demand.
- `abd0124103` → local 22: Keep nested background work on its invocation and handle route setup failures.
- `3f03a13e5e` → local 22: Accept saved Afterglow orders during queue outages and reject invalid SVG titles.
- `f236909c1f` → local 72: Initial commit.
- `3cba2015c0` → local 80: Skip exchange cleanup when all stream collectors have completed.
- `b0048f1730` → local 80: Isolate exchange inlining costs across nine JVM builds.
- `c78119c185` → local 80: Experiment with a direct byte reader inside the client exchange.
- `82453f50d9` → local 80: Compare HotSpot inlining and allocations for whole and typed calls.
- `e4eec123de` → local 80: Isolate handler switches from first suspension and caller changes.
- `1ed45d2c49` → local 80: Document HotSpot traps and paired middleware measurements.
- `a33b6189aa` → local 80: Reuse default headers, literal paths and total client readers.
- `f09e9eabdf` → local 80: Measure individual typed endpoint edits and record allocation sites.
- `dfb2b04ef9` → local 80: Document typed client allocation profiles and five-fork comparisons.
- `a30fbb35bc` → local 80: Prototype lazy exchange tracking and protect queued registrations from cancellation.
- `58012215c4` → local 80: Model exchange interleavings and benchmark eager and lazy trackers.
- `d507e24c4b` → local 80: Document exchange ownership, cancellation and paired benchmark results.
- `f9dc7ac7e2` → local 80: Prototype atomic exchange registration and drain resources in order.
- `27e72d7b59` → local 80: Measure resource handoffs, suspension and concurrent registration.
- `c858b7101c` → local 80: Document atomic handoff safety and allocation trade-offs.
- `f3c51c49d0` → local 80: Prototype a checked flow on the opened stream record.
- `31553929f8` → local 80: Benchmark flow forwarding, checked guards and collection scopes separately.
- `4474d2f191` → local 80: Document guard allocation profiles and cancellation counterexamples.
- `b8d9e9b2b7` → local 80: Measure conditional response guards on JVM clients and middleware.
- `39a283284b` → local 84: Prototype named coroutine events and gates in isolated tests.

## Publication and evidence boundaries

- No GitHub issues were created and no branch was pushed.
- The SSH observation found only remote main at f236909c1fcd28895219e814981ec87186160c8a, with no common ancestor with local main. Code-history publication remains separate.
- Original issue texts, messages, hashes and candidate suggestions are retained in the immutable inventory-snapshot.json for audit. Its old candidate labels are superseded by assignments.json and the rendered manifest.
- This import covers the captured refs, not later concurrent commits, reflog-only objects or unknown remote-only history.
- Work before the initial repository import cannot be recovered at commit granularity.
- Historical test statements remain documentary claims. Current implementation status and open-plan acceptance still require their normal verification.
- Review the local issue bodies and dispositions before publication; remap local links to actual GitHub numbers and reconcile stable markers again.
