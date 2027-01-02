# Benchmarks

Run each benchmark from the repository root. The module names are the same
on the command line and in the project manifest.

| Workload | Module |
|---|---|
| [Header storage, lookup and response construction](headers/README.md) | `headers` |
| [Coroutine boundaries and client exchanges](coroutines/README.md) | `coroutines` |
| [Route matching on three API tables](routing/README.md) | `routing` with `routing-jvm`, `routing-native` and `routing-wasm` |

The exchange comparison scripts apply patches to specific historical revisions
in disposable copies. Their paths inside those copies reflect the old layout.
For the Docker-based HTTP server comparisons see [HttpArena](../arena/README.md).
