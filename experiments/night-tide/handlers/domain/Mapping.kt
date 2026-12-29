package http

/** Only a case with no wire fields can substitute a value without losing a codec. */
class StatusCase<S : Status> @PublishedApi internal constructor(
    private val declared: S,
    description: String? = null,
) : Case<S>(declared, fixed(declared), description) {
    override fun description(text: String): StatusCase<S> = StatusCase(declared, text)

    fun <A : Any> asValue(value: A): Case<A> = Case(declared, fixed(value), description)
}

/** A response can represent exactly one value without sending it. */
fun <A : Any> fixed(value: A): Part<A, Anywhere> = PartOf([], { value }, { actual, _ ->
    // Status equality alone compares numbers. The endpoint also promises the declared instance.
    require(if (value is Status) actual === value else actual == value) {
        "A fixed response can only write the declared value."
    }
})
