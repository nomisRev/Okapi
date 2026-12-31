package http

/** A typed failure with no body. The singleton is also its own output. */
sealed class HttpError<E> private constructor(val status: Status) : Output<E>() {
    protected abstract val failure: E
    private val response = case(status).transform({ failure }, {})
    override val cases get() = response.cases
    override fun select(value: E) = response
    override fun decoder(status: Status) = response.decoder(status)

    data object Unauthorized : HttpError<Unauthorized>(Status.Unauthorized) {
        override val failure get() = this
    }
    data object NotFound : HttpError<NotFound>(Status.NotFound) {
        override val failure get() = this
    }
    data object Conflict : HttpError<Conflict>(Status.Conflict) {
        override val failure get() = this
    }
}
