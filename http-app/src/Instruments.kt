package http.app

/** An application span. The default runs the operation without recording it. */
interface Tracer {
    suspend fun <A> span(name: String, block: suspend () -> A): A

    object None : Tracer {
        override suspend fun <A> span(name: String, block: suspend () -> A): A = block()
    }
}

/** Application counters are independent of automatic HTTP measurements. */
fun interface Meter {
    fun increment(name: String)

    companion object {
        val None = Meter {}
    }
}
