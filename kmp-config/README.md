# kmp-config

Describe the settings a Kotlin application needs once. Inspect them before reading a source,
load each key from the first source that defines it, and report independent failures together.
The modules build for JVM, macOS Arm64 and Wasm/JS.

| Toolchain module | What it adds |
|---|---|
| [core](core/module.yaml) | `Config<A>`, sources, decoders, Arrow Raise and reports |
| [json](json/module.yaml) | `json(text, name)` via kotlinx.serialization |
| [yaml](yaml/module.yaml) | `yaml(text, name)` via Kaml |
| [toml](toml/module.yaml) | `toml(text, name)` via tomlkt |
| [http-config](http-config/module.yaml) | `http.config.port` and `http.config.origin` using the HTTP library's domain types |
| [vault](vault/README.md) | Read AWS Secrets Manager, HashiCorp Vault KV v2 and Azure Key Vault at startup |

Use `../kmp-config/core` from a sibling module, or depend on the adapters you use.
Each exports core. The two modules that use HTTP are `http-config` and `vault`.

## Describe the settings

```kotlin
import arrow.core.raise.Raise
import io.github.nomisrev.config.*
import http.Port
import http.config.port

data class Database(val host: String, val port: Port, val user: String, val password: Secret)
data class Settings(val primary: Database, val replica: Database)

val database = config(
    string("HOST").described("Database host").required(),
    port("PORT").default(Port(5432)),
    string("USER").required(),
    secret("PASSWORD").required(),
    ::Database,
)

val settings = config(database.prefixed("PRIMARY"), database.prefixed("REPLICA"), ::Settings)

context(_: Raise<Problems>)
fun read(args: Array<String>, local: Source): Loaded<Settings> =
    settings.load(arguments(args) overrides environment() overrides local)
```

With a map, `source("test", mapOf("PRIMARY_HOST" to "localhost"))` supplies one key.
`PRIMARY_PORT` defaults to 5432. If a higher priority source defines it as `abc`, the load
fails even when a lower priority source has a working port. An empty string is present.
A lookup that cannot read the key raises `Unavailable` and fails the load.

Use `config(a, b, ::Record)` for two to four independent settings. Nest records for larger
descriptions. Failures accumulate in declaration order. `map` changes the result of a successful
read and keeps its metadata. Mapping and constructing records should be pure. Acquire resources
after the whole load succeeds. See [the common tests](core/test/ConfigTest.kt).

## Decode and validate

```kotlin
enum class Mode { Read, Write }
val mode = enum<Mode>("MODE").optional()
val retries = int("RETRIES").validate("non-negative") { it >= 0 }.default(3)
val hosts = list(string, "HOSTS").required()
val hex = Decoder("hexadecimal integer") { it.toIntOrNull(16) }
val color = hex("COLOR").required()
```

The other decoders are `long`, `double`, `boolean` (lowercase true or false) and `duration`
(Kotlin's Duration parser). Enum names match exactly. A custom decoder returns null for
invalid text. A default is already typed. Its validation predicates are checked at run time
when the description is created. Predicates on input are checked at load time.

## Supply sources

- `arguments(args)` accepts `--KEY=value` and `--KEY value`. `dotenv(text)` reads one assignment
  per line with optional outer quotes and whole-line comments. No shell expansion, escaping
  or multiline values. In both, a later assignment to a key replaces an earlier one.
- `environment()` reads JVM or macOS process variables, Node's process environment or
  Deno's permission-checked environment. Browsers see no process variables. Pass a map of
  public settings there. A Worker can supply text bindings through `Source("bindings") { key -> ... }`.
- `json(text)`, `yaml(text)` and `toml(text)` take document contents. A mapping at the root
  supplies keys. Nested `PRIMARY` then `PORT` becomes `PRIMARY_PORT`. Keys retain their spelling.
  Two distinct paths producing the same key fail. A null is a present invalid value.
  Arrays supply lists, including empty lists. Scalar list input splits on commas and trims
  each item. Use an array to preserve embedded commas. A list is replaced as a whole.
- On JVM, `systemProperties()` reads JVM properties. `mountedSecrets(directory)` reads one
  UTF-8 file per requested key, preserving the final newline. Pass a trusted mount directory.
  A missing key falls through. A present file that cannot be read fails the lookup.
  `dotenv(path)`, `json(path)`, `yaml(path)` and `toml(path)` read an explicit `java.nio.file.Path`
  once. A missing explicit document fails immediately. Other hosts supply the text themselves.

Source construction can fail before a load, for example on malformed YAML. Use the same
`Raise<Problems>` for parsing and loading. With an already constructed source,
`settings.loadOrThrow(source)` returns `Settings` or throws `ConfigException`.

## Inspect without printing values

`settings.fields`, `settings.help()` and `settings.envTemplate()` work without sources.
The template comments out optional and defaulted keys. `loaded.value` is the record.
`loaded.explain()` identifies the winning sources, defaults and absent optionals.
`problems.report()` renders errors without the offending input. Keep keys, labels,
descriptions and validation messages safe to display. A custom callback that throws
propagates its own exception.

`Secret` masks accidental printing in data classes. It holds a string in memory and
`reveal()` returns it. The [launcher commands](../tools/review/design/29-config-commands.md) are separate work.

Run the shared tests from the repository root with
`./kotlin test -m core -m http-config -m json -m toml -m vault -m yaml`.
