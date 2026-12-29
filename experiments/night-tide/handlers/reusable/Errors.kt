package http

/** Experimental reusable descriptions. These hold codecs, never error results. */
sealed interface ErrorDescription {
    val statuses: Set<Status>
}

class ErrorOne<X> internal constructor(val output: Output<X>) : ErrorDescription {
    override val statuses: Set<Status> = output.statuses
}

class ErrorMore<P : ErrorDescription, Y> internal constructor(
    val previous: P,
    val output: Output<Y>,
) : ErrorDescription {
    override val statuses: Set<Status> = previous.statuses + output.statuses

    init {
        check(statuses.size == previous.statuses.size + output.statuses.size) {
            "Two errors declare the same status."
        }
    }
}

fun <X> errors(output: Output<X>) = ErrorOne(output)
fun <P : ErrorDescription, Y> P.errors(output: Output<Y>) = ErrorMore(this, output)

fun <X, Y> errors(first: Output<X>, second: Output<Y>) = errors(first).errors(second)
fun <X, Y, Z> errors(first: Output<X>, second: Output<Y>, third: Output<Z>) =
    errors(first, second).errors(third)

fun <P : ErrorDescription, X, Y> P.errors(first: Output<X>, second: Output<Y>) =
    errors(first).errors(second)

fun <P : ErrorDescription, X, Y, Z> P.errors(first: Output<X>, second: Output<Y>, third: Output<Z>) =
    errors(first, second).errors(third)
