@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.jsonschema

import http.Schema
import kotlinx.serialization.*
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.json.*
import kotlinx.serialization.modules.*
import kotlin.reflect.KClass

// A component can be shared across operations when the rules that shape the wire agree.
// classDiscriminatorMode controls writing only. The polymorphic decoder still reads a tag.
internal data class Encoding(
    val discriminator: String,
    val mode: ClassDiscriminatorMode,
    val array: Boolean,
    val naming: JsonNamingStrategy?,
    val explicitNulls: Boolean,
    val ignoreUnknown: Boolean,
    val structuredKeys: Boolean,
    val decoding: Decoding?,
    val registrations: Registrations,
    val dynamic: Set<KClass<*>>,
) {
    fun tag(descriptor: SerialDescriptor): String =
        descriptor.annotations.filterIsInstance<JsonClassDiscriminator>().firstOrNull()?.discriminator ?: discriminator

    fun closed(descriptor: SerialDescriptor): Boolean =
        !ignoreUnknown && descriptor.annotations.none { it is JsonIgnoreUnknownKeys }

    fun field(descriptor: SerialDescriptor, index: Int): String {
        val name = descriptor.getElementName(index)
        return naming?.serialNameForJson(descriptor, index, name) ?: name
    }

    fun aliases(descriptor: SerialDescriptor, index: Int): List<String> {
        if (decoding == null) return []
        // kotlinx.serialization's naming strategy and case-insensitive lookup both use
        // the deserialization names table, even when useAlternativeNames is disabled.
        val lookup = if (descriptor.kind == SerialKind.ENUM) decoding.ignoreCase else naming != null
        if (!decoding.alternatives && !lookup) return []
        return descriptor.getElementAnnotations(index).filterIsInstance<JsonNames>().flatMap { it.names.toList() }
    }
}

internal data class Decoding(val alternatives: Boolean, val coerce: Boolean, val ignoreCase: Boolean)

internal class Encodings {
    private val modules = mutableMapOf<SerializersModule, Registrations>()

    fun forValue(body: Schema.Described, direction: Direction): Encoding {
        val config = (body.format as? Json)?.configuration ?: Json.configuration
        val module = body.format?.serializersModule ?: EmptySerializersModule()
        val registered = modules.getOrPut(module) { Registrations().also(module::dumpTo) }
        val decoding = direction == Direction.Decode
        val separate = decoding && (!config.explicitNulls || config.coerceInputValues || config.decodeEnumsCaseInsensitive ||
            (config.useAlternativeNames || config.namingStrategy != null) && registered.hasAliases(body.descriptor))
        return Encoding(
            body.discriminator,
            if (decoding) ClassDiscriminatorMode.POLYMORPHIC else config.classDiscriminatorMode,
            config.useArrayPolymorphism, config.namingStrategy, config.explicitNulls, config.ignoreUnknownKeys,
            config.allowStructuredMapKeys,
            if (separate) Decoding(config.useAlternativeNames, config.coerceInputValues, config.decodeEnumsCaseInsensitive) else null,
            registered, if (decoding) registered.readDefaults else registered.writeDefaults,
        )
    }
}

// Inspect registrations without calling user providers. The descriptor carries neither the
// type arguments for a contextual factory nor the possible results of a default provider.
internal class Registrations : SerializersModuleCollector {
    val contextual = mutableMapOf<KClass<*>, KSerializer<*>>()
    val subtypes = mutableMapOf<KClass<*>, MutableList<KSerializer<*>>>()
    val readDefaults = mutableSetOf<KClass<*>>()
    val writeDefaults = mutableSetOf<KClass<*>>()

    // Keep a single component for ordinary records. An alias in a nested type also
    // changes the references of its parents, including recursive ones.
    fun hasAliases(root: SerialDescriptor): Boolean {
        val seen = mutableSetOf<SerialDescriptor>()
        fun visit(descriptor: SerialDescriptor): Boolean {
            if (!seen.add(descriptor)) return false
            if (descriptor.kind == PolymorphicKind.OPEN)
                return subtypes[descriptor.capturedKClass].orEmpty().any { visit(it.descriptor) }
            if (descriptor.kind == SerialKind.CONTEXTUAL)
                contextual[descriptor.capturedKClass]?.let { return visit(it.descriptor) }
            return (0 until descriptor.elementsCount).any { index ->
                descriptor.getElementAnnotations(index).any { it is JsonNames } ||
                    visit(descriptor.getElementDescriptor(index))
            }
        }
        return visit(root)
    }

    override fun <T : Any> contextual(kClass: KClass<T>, serializer: KSerializer<T>) {
        contextual[kClass] = serializer
    }

    override fun <T : Any> contextual(kClass: KClass<T>, provider: (List<KSerializer<*>>) -> KSerializer<*>) = Unit

    override fun <Base : Any, Sub : Base> polymorphic(
        baseClass: KClass<Base>, actualClass: KClass<Sub>, actualSerializer: KSerializer<Sub>,
    ) {
        subtypes.getOrPut(baseClass) { mutableListOf() }.add(actualSerializer)
    }

    override fun <Base : Any> polymorphicDefaultSerializer(
        baseClass: KClass<Base>, defaultSerializerProvider: (Base) -> SerializationStrategy<Base>?,
    ) {
        writeDefaults.add(baseClass)
    }

    override fun <Base : Any> polymorphicDefaultDeserializer(
        baseClass: KClass<Base>, defaultDeserializerProvider: (String?) -> DeserializationStrategy<Base>?,
    ) {
        readDefaults.add(baseClass)
    }
}
