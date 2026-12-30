package http

import kotlin.reflect.KProperty

/** A namespace that collects delegated endpoints and nested groups in declaration order. */
abstract class Group {
    private val entries = linkedSetOf<Operation>()

    /** A snapshot for OpenAPI or other consumers. Including the same group twice keeps each operation once. */
    val operations: List<Operation> get() = entries.toList()

    internal fun add(operation: Operation) {
        entries.add(operation)
    }
}

/** A delegated endpoint takes its property name as its operation ID unless it already has one. */
operator fun <I, E, O> Endpoint<I, E, O>.provideDelegate(owner: Any?, property: KProperty<*>): Endpoint<I, E, O> {
    val named = if (documentation.id == null) id(property.name) else this
    if (owner is Group) owner.add(named)
    return named
}

operator fun <I, E, O> Endpoint<I, E, O>.getValue(owner: Any?, property: KProperty<*>): Endpoint<I, E, O> = this

/** Include the child's operations while retaining its concrete type for direct calls. */
operator fun <G : Group> G.provideDelegate(owner: Group, property: KProperty<*>): G {
    operations.forEach(owner::add)
    return this
}

operator fun <G : Group> G.getValue(owner: Group, property: KProperty<*>): G = this
