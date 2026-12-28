---
name: kotlin-flow-guards
description: Design, optimize and test Kotlin Flow wrappers for resource-backed streams. Use for AbstractFlow, collectSafely, per-chunk overhead, escaping collectors, cancellation or context propagation across a stream boundary.
---

# Kotlin Flow guards

The experiment used kotlinx.coroutines 1.11.0. Check the resolved version before relying on its implementation.

## Identify what the guard owns

Trace the source, wrapper, downstream collector and resource owner. Write down who can end the
stream, how the reader learns it expired, and who waits for release. Ordinary transformations
usually need only a flow operator. A reader can retain a response body after its exchange closes.
In that case, specify single versus repeat collection, the decision point for accepting a reader,
and the behavior of a late collection before touching the wrapper.

Treat two costs separately.

* **Per collection.** A builder, captures, state machines, context nodes and a child job can allocate
  even for one chunk. A distinct `coroutineScope` lets close cancel and join a collection while
  its reader survives. It also waits for children started during collection. Replacing it with
  the reader's job changes both properties. Joining a job from within itself can hang.
* **Per emission.** A relay like `collect { emit(it) }` and nested checked collectors can add work
  to every chunk. Test a one-chunk and a many-chunk case with the same total byte count as well
  as fixed chunk sizes. Include empty, unread and early-stop paths that never reach steady emission.

## Choose a change

1. Keep `flow { … }` as a control. If emission is a pure pass-through, try
   `source.collect(this@flow)` alone. Keep transformation, accounting or validation if it exists.
2. Where a state object is already allocated per resource, try making that record a private
   [AbstractFlow](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.flow/-abstract-flow/)
   and implement `collectSafely`. Limit the experimental opt-in to that class. Its final `collect`
   installs the checked collector and releases the intercepted continuation. Forward the supplied
   collector to `source.collect`. Keep the public type `Flow<T>`. Use the
   [worked example and ownership tests](references/collection.md) for a resource guard.
3. Compare the record with and without a relay. Measure before attributing a saving to a deleted
   lambda. The JVM may have eliminated it already, or a new caller shape may cost more.
4. Treat direct implementations of [Flow](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.flow/-flow/)
   as an experiment. Its inheritance surface is unstable. A source may lack per-emission
   cancellation checks, even `flowOf(a, b)`. Preserve context checks and exception transparency.
   Never call an upstream `collectSafely` directly or depend on internal `SafeCollector` APIs.

Run the ownership tests for the changed path and its fallback. Separate observable failures from
timings. Keep the narrower safe version if a shortcut loses a guarantee. Report the opt-in,
affected platforms, bytes per call and per chunk, and timing ranges. For JVM work, the
[HotSpot skill](../hotspot-performance/SKILL.md) covers generated code and paired runs.
