# 28. Configuration in common Kotlin

Promote the [experiment](../experiments/config/README.md) to a library under `kmp-config/`.
A command line tool and a server should be able to share the whole description. No HTTP
dependency in the core or the format adapters. Keep the adapters independently selectable.

```kotlin
data class Database(val host: String, val port: Port, val user: String, val password: Secret)
val database = config(
    string("HOST").required(),
    port("PORT").default(Port(5432)),
    string("USER").required(),
    secret("PASSWORD").required(),
    ::Database,
)
val settings = config(database.prefixed("PRIMARY"), database.prefixed("REPLICA"), ::Settings)
```

- A key has a decoder and a presence policy. A predicate can narrow the decoded value.
  Defaults must satisfy predicates too. Preserve the descriptions through mapping and nesting.
- Resolve each key independently, left to right. Only absence advances. Treat a malformed
  document, a denied read and an invalid value as failures. Preserve the source name.
- Accumulate independent failures in declaration order with Arrow. A failed product
  never calls its constructor. Keep values out of errors, help and origin reports.
- Try maps, arguments, process variables, JVM properties, dotenv and mounted secrets.
  Use the host to acquire a document once. Parse it with the JSON, YAML or TOML adapter.
  Test a prefixed record and lists across all three. Document how nested keys map to text.
- Put `Port` and `Origin` in a separate HTTP adapter. Leave engine options on the engine.
- Use the JVM, Wasm/JS and macOS test suites. [Startup commands](29-config-commands.md)
  consume the same descriptions as an application.

Open for later examples are conditional settings, reload, remote secret stores and
generation of larger constructor overloads. A client can fetch a snapshot before startup today.
