---
name: no-annotation-driven-apis
description: Simon rejects annotation-based API description in library design; prefers value-level DSLs
metadata:
  node_type: memory
  type: feedback
  originSessionId: 05cffd05-9197-4c99-90aa-d43013408131
  modified: 2026-12-18T15:14:09.157Z
---

On 2026-12-18 I proposed a layer that derived an HTTP endpoint from `@Serializable` classes carrying `@InPath`, `@InHeader`, `@InBody` and `@Status` annotations. Simon answered: "I **hate** the annotations... I kind-of like the first design" (the first design was a value-level DSL with explicit field handles and a user-written `when`).

**Why:** his words give no reason beyond the dislike. My reading: he wants descriptions to be ordinary typed values (functional style), not metadata on classes.

**How to apply:** when designing APIs for him (see [[typed-http-goal]]), do not propose annotations as the way to describe behaviour. Offer values, lambdas or property references. A bare `@Serializable` on a record class is fine: asked on 2026-12-18 whether it is "the same thing you hate", he answered "This is acceptable, but (small) compiler plugin or KSP is also acceptable". So code generation from the class declaration is allowed; annotations that say where a field goes on the wire are not.
