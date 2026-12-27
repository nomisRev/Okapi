# What can a serializer tell OpenAPI?

Investigation on 2026-12-27 against `25a4bb7`. Keep the endpoint as it is.

```kotlin
val source = Endpoint(GET, "source", ok(json<Source>()))
```

**Start with the serializer selected by the format and the active JSON configuration.** A generated sealed serializer usually gives us both the alternatives and their tags. Inherited fields are already there. I would defer KSP until we have a concrete need to publish the names of parent types. It cannot infer an arbitrary deserializer's choices.

## The same Kotlin type has several representations

[DerivationTest.kt](DerivationTest.kt) describes a sealed `Source` with a `Card(number)` and a `Bank(iban)`. Their serialized names are `card` and `bank`. The hierarchy specifies `@JsonClassDiscriminator("via")`. These are bytes the JVM serializer produced for the card.

| Declared body and codec | JSON | What follows |
|---|---|---|
| `json<Source>()` | `{"via":"card","number":"42"}` | Require the tag and put a different `const` on each branch. The branches exclude each other, so use `oneOf`. |
| `json<Source.Card>()` | `{"number":"42"}` | Use the record by itself. Keep tag constraints local to the union. |
| Global `classDiscriminator = "method"` | `{"via":"card","number":"42"}` | The hierarchy's annotation wins. |
| `useArrayPolymorphism = true` | `["card",{"number":"42"}]` | A `oneOf` of two-element arrays. Constrain the first item with the tag and the second with the record. |
| `classDiscriminatorMode = ALL_JSON_OBJECTS` | `{"via":"card","number":"42"}` | Even the directly declared record writes the tag. |
| `classDiscriminatorMode = NONE` | `{"number":"42"}` | Output can be described by an `anyOf` of known records. Reading this very output back as `Source` failed. |

The last row matters for a framework that generates both sides. A union of possible outputs cannot promise an input decoder. The prototype only tests response generation here. Production should distinguish the direction and flag a generated polymorphic codec that cannot read its own output. FastAPI's separation of validation and serialization schemas is useful precedent.

[JSON Schema Core §10.2.1](https://json-schema.org/draft/2020-12/json-schema-core#section-10.2.1) counts matching branches. [OpenAPI 3.2 §4.25](https://spec.openapis.org/oas/v3.2.0.html#discriminator-object) makes a discriminator a hint. Our existing `allOf` of a record reference and a tag restriction is useful here. A mapping alone would leave overlapping records ambiguous.

## Where the information stops

**Two deserializers with equal descriptors make opposite decisions.** The same [content serializer](DerivationTest.kt) was instantiated twice with a Boolean. Both reported `SEALED` and zero elements. With `ignoreUnknownKeys = true`, one accepted `{"number":"42","iban":"BE"}` as a bank and re-encoded only `{"iban":"BE"}`. The other rejected the input. Knowing the classes of all alternatives would still leave the selection policy unknown. Even successful decoding can lose a field. This is the issue in OpenAPI-kt's `issues/anyof-of-objects-read-as-oneof.md`.

In the original generator this serializer causes an `ArrayIndexOutOfBoundsException` when reading element 1. `JsonElement` also reports `SEALED`, with five elements in a different layout. It produced an empty `oneOf`. Check known JSON tree types before processing sealed hierarchies. Recognize the generated layout defensively. For opaque serializers, leave the schema unconstrained and report the limitation during generation. The patch only does the fallback.

**Inheritance does not establish an intersection.** We compared a flat class, an implementation of two interfaces and a class inheriting a serialized `id` from its parent. All three expose `CLASS`, required `id: Int` and `name: String`, and no captured KClass. Their serial names differ. All three produced `{"id":1,"name":"Sam"}` and the same schema under different names. The flat record is sufficient. Adding `allOf` references to inferred parents can even change validation if one forbids additional properties. A nested property stays nested.

**The module helps with open types.** A contextual `User` resolved to the registered record. For a polymorphic `Message`, the module listed `sms` and still decoded `email` through a default provider. Listing known subclasses as an exhaustive union would reject a real message. Check for dynamic providers and unresolved registrations before claiming completeness. The patch leaves open types unconstrained.

**Field names and omission depend on the codec.** Two classes with different default values exposed identical field names, types and optionality. With snake case and `explicitNulls = false`, an explicit null disappeared and a non-null default came back on read. We can derive the encoded spelling and avoid requiring an omitted nullable field. The descriptor alone cannot recover the actual default value. Custom transforms, aliases, collisions, unknown keys and decoder coercions need separate coverage.

## How six frameworks do it

I read the following source paths directly. Paths are relative to the [pinned checkouts](../../research-frameworks/README.md). These are source comparisons. Only the Kotlin examples above were run.

| Framework | Decision and evidence |
|---|---|
| Tapir | Scala 3 derivation collects the subtypes and optionally adds a discriminator. The renderer emits `oneOf` for a coproduct and properties for a product. `tapir/core/src/main/scala-3/sttp/tapir/generic/auto/SchemaMagnoliaDerivation.scala:84–106`, `tapir/docs/apispec-docs/src/main/scala/sttp/tapir/docs/apispec/schema/TSchemaToASchema.scala:41–83`. |
| FastAPI and Pydantic | FastAPI can request distinct input and output definitions. Pydantic defaults ordinary unions to `anyOf`, emits `oneOf` with a mapping when it can identify a tagged union's discriminator, and walks model fields for records. `fastapi/fastapi/_compat/v2.py:318–360`, `pydantic/pydantic/json_schema.py:1422–1525,1896–1915`. |
| ZIO Schema and ZIO HTTP | The schema has explicit cases and records. The HTTP renderer uses `oneOf` for nontrivial enums even without a discriminator, with separate handling for named tags and wrappers. Its tuple conversion explicitly uses `allOf`. `zio-schema/zio-schema/shared/src/main/scala/zio/schema/Schema.scala:732,933`, `zio-http/zio-http/shared/src/main/scala/zio/http/endpoint/openapi/JsonSchema.scala:942–990,1108–1121,1307`. |
| Effect Schema | The author can choose `oneOf`. The default is `anyOf`. Export relaxes an exclusive union to `anyOf` when approximating branch constraints could introduce overlap. `effect/packages/effect/src/Schema.ts:4970–5004`, `effect/packages/effect/src/SchemaRepresentation.ts:2693–2704`. |
| Springdoc and Swagger Core | Jackson's subtype metadata can produce a parent reference under a child's `allOf`. Springdoc collects composed children into `oneOf`, including a concrete base where applicable. This depends on subtype information beyond a flat list of fields. `swagger-core/modules/swagger-core/src/main/java/io/swagger/v3/core/jackson/ModelResolver.java:2041–2102`, `springdoc-openapi/springdoc-openapi-starter-common/src/main/java/org/springdoc/core/converters/PolymorphicModelConverter.java:264–279,425–463`. |
| ASP.NET Core and System.Text.Json | The exporter uses configured derived types to build `anyOf`, adds tag constants and can include a concrete base. ASP.NET adds mappings where possible. `runtime/src/libraries/System.Text.Json/src/System/Text/Json/Schema/JsonSchemaExporter.cs:88–179`, `aspnetcore/src/OpenApi/src/Extensions/JsonNodeSchemaExtensions.cs:421–460`. |

For Kotlin, see `kotlinx.serialization/core/commonMain/src/kotlinx/serialization/SealedSerializer.kt:103–115,143–151` and `descriptors/ContextAware.kt:45–83` in the same folder. Under `kotlinx.serialization/formats/json/commonMain/src/kotlinx/serialization/json/`, see `internal/Polymorphic.kt:19–33,80–104`, `JsonContentPolymorphicSerializer.kt:67–100` and `JsonElementSerializers.kt:18–36,60–88`. The current generated layout is an implementation detail. The [content serializer](https://kotlinlang.org/api/kotlinx.serialization/kotlinx-serialization-json/kotlinx.serialization.json/-json-content-polymorphic-serializer/) and [module lookup](https://kotlinlang.org/api/kotlinx.serialization/kotlinx-serialization-core/kotlinx.serialization.descriptors/get-polymorphic-descriptors.html) document their limits.

## Reproduce

From the repository root, prepare the four official schema files as in [issue 4](../../issues/4-openapi.md#independent-check-when-the-fixture-changes). Run `sh experiments/openapi-derivation/run.sh`. The script copies two modules to a temporary directory, omits the documentation plugin, runs the descriptor probes on the original code, then applies [the experimental patch](library.patch) only to that copy. It prints the directory containing both logs, the generated document and the response bodies.

The patched run passed 43 JVM tests, including the 41 existing ones. [WireTest.kt](WireTest.kt) collects responses from in-memory handlers. [check.py](check.py) validates the document against the OpenAPI 3.2 base schema, checks 27 responses and rejects 12 negative examples. Some positive examples include an unconstrained schema or property for arbitrary JSON, an opaque serializer or an open type. Passing those examples cannot establish precise validation.

The patch stores the Json instance for convenience and separates components by codec. Production needs a deliberate cache key, handling for non-JSON formats, input and output tests, and checks on the other platforms. No request-time validator or new endpoint DSL was added.
