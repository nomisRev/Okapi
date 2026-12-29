# Choosing what 412 means

Run `python3 -B experiments/conditional-endpoints/run.py --wasm`
from the repository root. Omit `--wasm` for JVM alone. The runner stages the
[pinned comparison](../run.py) in a temporary directory. It extracts the existing
metadata codec as `cacheMetadata()`. The catalogue model lives in the KSP
input module so the generated cases can refer to it.

[Custom.kt](Custom.kt) declares one endpoint. Only its request gets
`withConditions`. [The generated constructors](Responses.kt) let the application
choose each response independently.

| Status | Type | Fields |
| --- | --- | --- |
| 200 | `ReadReply.Fresh` | JSON catalogue, Content-Language and cache metadata |
| 304 | `ReadReply.Same` | Cache metadata only |
| 404, 406 | `ReadError.Missing`, `ReadError.Unacceptable` | None |
| 412 | `ReadError.Changed` | X-Current-Revision |

The [scoped responder](Composition.kt) uses the comparison's gzip selection
inside the handler's transaction. The application maps its three outcomes,
including the current revision on a failed precondition. Only the application
knows whether it wants to expose that revision. The standard
`conditional(body)` already claims 412, so adding this error alongside it
fails at endpoint construction. Each status needs one owner.

Use the standard shape when a bodyless 412 as a result is enough. Here the
extra control costs two application types, a mapping in the handler and an
ordinary client projection. Even that projection still has `Raise<ReadError>`
including `Changed`. Narrowing it would require deciding what to do with an
unsolicited 412. A generic responder also needs the explicit
`Responder<Catalogue>` parameter because the application chooses its own
success type. This experiment covers a buffered GET in the in-memory client.
It does not infer a safe compression policy for arbitrary outputs.
