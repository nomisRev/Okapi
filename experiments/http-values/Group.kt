package tickets

import http.Operation
import kotlin.properties.ReadOnlyProperty
import kotlin.reflect.KProperty

abstract class Group {
    private val entries = mutableMapOf<String, Operation>()
    val operations: Map<String, Operation> get() = entries.toMap()

    protected operator fun <T : Operation> T.provideDelegate(owner: Group, property: KProperty<*>): ReadOnlyProperty<Group, T> {
        owner.entries[property.name] = this
        return ReadOnlyProperty { _, _ -> this }
    }

    protected operator fun <G : Group> G.provideDelegate(owner: Group, property: KProperty<*>): ReadOnlyProperty<Group, G> {
        for ([name, operation] in operations) owner.entries["${property.name}.$name"] = operation
        return ReadOnlyProperty { _, _ -> this }
    }
}
