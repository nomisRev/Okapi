package http

import kotlin.jvm.JvmName

// Keep each complete output for the eventual interpreter. Check wire collisions
// as soon as the user appends an alternative, even before returns is called.
class More<B, Y> internal constructor(
    internal val previous: B,
    internal val last: Output<Y>,
    earlier: Set<Status>,
) {
    private val statuses = earlier + last.statuses

    init {
        check(statuses.size == earlier.size + last.statuses.size) { "Two errors declare the same status." }
    }

    fun <Z> errors(output: Output<Z>) = More(this, output, statuses)
    inline fun <reified Z : Status> errors(status: Z) = errors(exact(status))
}

fun <I, X, Y> EndpointBuilder<I, X>.errors(output: Output<Y>) = More(this, output, errors.statuses)
inline fun <I, X, reified Y : Status> EndpointBuilder<I, X>.errors(status: Y) = errors(exact(status))

fun <I, S, X, Y> ResponseStep<I, S, X>.errors(output: Output<Y>) = More(this, output, errors.statuses)
inline fun <I, S, X, reified Y : Status> ResponseStep<I, S, X>.errors(status: Y) = errors(exact(status))

// Only the finishers know the number of contexts that the existing interpreter supports.
@JvmName("finishTwo")
fun <I, X, Y, O> More<EndpointBuilder<I, X>, Y>.returns(output: Output<O>) =
    pair(previous.append(last).returns(output))

@JvmName("finishThree")
fun <I, X, Y, Z, O> More<More<EndpointBuilder<I, X>, Y>, Z>.returns(output: Output<O>) =
    triple(previous.previous.append(combine(previous.last, last)).returns(output))

@JvmName("finishTwoSecured")
fun <I, C, A, X, Y, O> More<ResponseStep<I, Authenticated<C, A>, X>, Y>.returns(output: Output<O>) =
    pair(previous.append(last).returns(output))

@JvmName("finishThreeSecured")
fun <I, C, A, X, Y, Z, O> More<More<ResponseStep<I, Authenticated<C, A>, X>, Y>, Z>.returns(output: Output<O>) =
    triple(previous.previous.append(combine(previous.last, last)).returns(output))

@JvmName("finishTwoEmpty")
fun <I, X, Y> More<EndpointBuilder<I, X>, Y>.returns(status: Status) = returns(case(status))

@JvmName("finishThreeEmpty")
fun <I, X, Y, Z> More<More<EndpointBuilder<I, X>, Y>, Z>.returns(status: Status) = returns(case(status))

@JvmName("finishTwoSecuredEmpty")
fun <I, C, A, X, Y> More<ResponseStep<I, Authenticated<C, A>, X>, Y>.returns(status: Status) = returns(case(status))

@JvmName("finishThreeSecuredEmpty")
fun <I, C, A, X, Y, Z> More<More<ResponseStep<I, Authenticated<C, A>, X>, Y>, Z>.returns(status: Status) =
    returns(case(status))
