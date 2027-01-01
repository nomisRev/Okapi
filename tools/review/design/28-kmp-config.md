# 28. Configuration in common Kotlin

**Implemented in [kmp-config](../../../kmp-config/README.md)** from the [experiment](https://github.com/nomisRev/Okapi/blob/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/config/README.md).
A command line tool and a server can share the description. Only the HTTP adapter depends on HTTP.
The three format adapters can be used independently.

```kotlin
data class Database(val host: String, val port: Port, val user: String, val password: Secret)
data class Settings(val primary: Database, val replica: Database)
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

The suite covers 17 common cases on JVM, Wasm/JS and macOS Arm64 plus three JVM file and
process cases. A Wasm program also read a test variable on Node and Deno. With permission
withheld on Deno, the same program received `Problem.Unreadable` despite a default.

Constructor overloads cover two to four inputs. Larger records currently use composition.
[Issue 38](38-vaults.md) adds remote secret stores. Conditional settings and reload remain open.
