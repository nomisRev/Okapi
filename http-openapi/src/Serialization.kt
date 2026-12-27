@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.openapi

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
}

internal class Encodings {
    private val modules = mutableMapOf<SerializersModule, Registrations>()

    fun forBody(body: Schema.Described, request: Boolean): Encoding {
        val config = (body.format as? Json)?.configuration ?: Json.configuration
        val module = body.format?.serializersModule ?: EmptySerializersModule()
        val registered = modules.getOrPut(module) { Registrations().also(module::dumpTo) }
        return Encoding(
            body.discriminator,
            if (request) ClassDiscriminatorMode.POLYMORPHIC else config.classDiscriminatorMode,
            config.useArrayPolymorphism, config.namingStrategy, config.explicitNulls, config.ignoreUnknownKeys,
            registered, if (request) registered.readDefaults else registered.writeDefaults,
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
