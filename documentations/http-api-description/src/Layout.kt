@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.jsonschema

import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.capturedKClass

// Descriptor equality can omit property names, optionality and annotations. Compare
// those too before reusing a component, including on nested types with the same name.
internal class Layout(private val descriptor: SerialDescriptor) {
    override fun hashCode(): Int = descriptor.hashCode()

    override fun equals(other: Any?): Boolean {
        if (other !is Layout) return false
        if (descriptor === other.descriptor) return true
        if (descriptor != other.descriptor) return false
        val seen = mutableSetOf<Pair<SerialDescriptor, SerialDescriptor>>()
        fun same(a: SerialDescriptor, b: SerialDescriptor): Boolean {
            if (a === b) return true
            if (a != b || a.kind != b.kind || a.capturedKClass != b.capturedKClass ||
                a.annotations != b.annotations || a.elementsCount != b.elementsCount) return false
            for (i in 0 until a.elementsCount) {
                if (a.getElementName(i) != b.getElementName(i) ||
                    a.isElementOptional(i) != b.isElementOptional(i) ||
                    a.getElementAnnotations(i) != b.getElementAnnotations(i)) return false
            }
            if (!seen.add(a to b)) return true
            return (0 until a.elementsCount).all { same(a.getElementDescriptor(it), b.getElementDescriptor(it)) }
        }
        return same(descriptor, other.descriptor)
    }
}
