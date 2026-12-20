package http

import arrow.core.Tuple4
import arrow.core.Tuple5
import arrow.core.Tuple6
import arrow.core.Tuple7
import arrow.core.Tuple8
import arrow.core.Tuple9
import kotlin.jvm.JvmName

// `with`: a security and what every request has with it. `val xero = oauth.with(Header.string("Xero-Tenant-Id"))`.
//
// What the security reads grows flat: a pair, a triple, and then the tuples of Arrow, up to nine.
// `oauth.with(tenant).with(region)` and `oauth.with(tenant, region)` are the same `Security<Triple<String, String, String>, …>`.
// To give them names, see [Security.transform].
//
// It is one function for each size of what is there and each number of parts that are added: 36 short functions.
// A security that reads nine values and takes a tenth reads a pair of the nine and the tenth. Open an issue if you need more than nine.

/**
 * This security with one part more: a header or a query parameter that every request has with the credential.
 * A client gives the two together, once, and a server verifies them together: see [Authentication].
 *
 * A request without a credential is answered as one, whatever else it lacks. A request with a credential and without the part
 * is one that cannot be read. A body or a capture of a path is refused at run time, when the security is created: they are input.
 */
fun <A, B, K : Security.Kind> Security<A, K>.with(second: Part<B, InRequest>): Security<Pair<A, B>, K> =
    withPart(second, { a, b -> Pair(a, b) }, { it.first }, { it.second })

// ---- One part more, for each size of what is there.

@JvmName("with2And1")
fun <A, B, C, K : Security.Kind> Security<Pair<A, B>, K>.with(third: Part<C, InRequest>): Security<Triple<A, B, C>, K> =
    withPart(third, { had, new -> Triple(had.first, had.second, new) }, { Pair(it.first, it.second) }, { it.third })

@JvmName("with3And1")
fun <A, B, C, D, K : Security.Kind> Security<Triple<A, B, C>, K>.with(fourth: Part<D, InRequest>): Security<Tuple4<A, B, C, D>, K> =
    withPart(fourth, { had, new -> Tuple4(had.first, had.second, had.third, new) }, { Triple(it.first, it.second, it.third) }, { it.fourth })

@JvmName("with4And1")
fun <A, B, C, D, E, K : Security.Kind> Security<Tuple4<A, B, C, D>, K>.with(fifth: Part<E, InRequest>): Security<Tuple5<A, B, C, D, E>, K> =
    withPart(fifth, { had, new -> Tuple5(had.first, had.second, had.third, had.fourth, new) }, { Tuple4(it.first, it.second, it.third, it.fourth) }, { it.fifth })

@JvmName("with5And1")
fun <A, B, C, D, E, F, K : Security.Kind> Security<Tuple5<A, B, C, D, E>, K>.with(sixth: Part<F, InRequest>): Security<Tuple6<A, B, C, D, E, F>, K> =
    withPart(sixth, { had, new -> Tuple6(had.first, had.second, had.third, had.fourth, had.fifth, new) }, { Tuple5(it.first, it.second, it.third, it.fourth, it.fifth) }, { it.sixth })

@JvmName("with6And1")
fun <A, B, C, D, E, F, G, K : Security.Kind> Security<Tuple6<A, B, C, D, E, F>, K>.with(seventh: Part<G, InRequest>): Security<Tuple7<A, B, C, D, E, F, G>, K> =
    withPart(seventh, { had, new -> Tuple7(had.first, had.second, had.third, had.fourth, had.fifth, had.sixth, new) }, { Tuple6(it.first, it.second, it.third, it.fourth, it.fifth, it.sixth) }, { it.seventh })

@JvmName("with7And1")
fun <A, B, C, D, E, F, G, H, K : Security.Kind> Security<Tuple7<A, B, C, D, E, F, G>, K>.with(eighth: Part<H, InRequest>): Security<Tuple8<A, B, C, D, E, F, G, H>, K> =
    withPart(eighth, { had, new -> Tuple8(had.first, had.second, had.third, had.fourth, had.fifth, had.sixth, had.seventh, new) }, { Tuple7(it.first, it.second, it.third, it.fourth, it.fifth, it.sixth, it.seventh) }, { it.eighth })

@JvmName("with8And1")
fun <A, B, C, D, E, F, G, H, I, K : Security.Kind> Security<Tuple8<A, B, C, D, E, F, G, H>, K>.with(ninth: Part<I, InRequest>): Security<Tuple9<A, B, C, D, E, F, G, H, I>, K> =
    withPart(ninth, { had, new -> Tuple9(had.first, had.second, had.third, had.fourth, had.fifth, had.sixth, had.seventh, had.eighth, new) }, { Tuple8(it.first, it.second, it.third, it.fourth, it.fifth, it.sixth, it.seventh, it.eighth) }, { it.ninth })

// ---- Several parts in one call: the same as one after the other.

fun <A, B, C, K : Security.Kind> Security<A, K>.with(second: Part<B, InRequest>, third: Part<C, InRequest>): Security<Triple<A, B, C>, K> =
    with(second).with(third)

@JvmName("with2And2")
fun <A, B, C, D, K : Security.Kind> Security<Pair<A, B>, K>.with(
    third: Part<C, InRequest>,
    fourth: Part<D, InRequest>,
): Security<Tuple4<A, B, C, D>, K> =
    with(third).with(fourth)

@JvmName("with3And2")
fun <A, B, C, D, E, K : Security.Kind> Security<Triple<A, B, C>, K>.with(
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
): Security<Tuple5<A, B, C, D, E>, K> =
    with(fourth).with(fifth)

@JvmName("with4And2")
fun <A, B, C, D, E, F, K : Security.Kind> Security<Tuple4<A, B, C, D>, K>.with(
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
): Security<Tuple6<A, B, C, D, E, F>, K> =
    with(fifth).with(sixth)

@JvmName("with5And2")
fun <A, B, C, D, E, F, G, K : Security.Kind> Security<Tuple5<A, B, C, D, E>, K>.with(
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
): Security<Tuple7<A, B, C, D, E, F, G>, K> =
    with(sixth).with(seventh)

@JvmName("with6And2")
fun <A, B, C, D, E, F, G, H, K : Security.Kind> Security<Tuple6<A, B, C, D, E, F>, K>.with(
    seventh: Part<G, InRequest>,
    eighth: Part<H, InRequest>,
): Security<Tuple8<A, B, C, D, E, F, G, H>, K> =
    with(seventh).with(eighth)

@JvmName("with7And2")
fun <A, B, C, D, E, F, G, H, I, K : Security.Kind> Security<Tuple7<A, B, C, D, E, F, G>, K>.with(
    eighth: Part<H, InRequest>,
    ninth: Part<I, InRequest>,
): Security<Tuple9<A, B, C, D, E, F, G, H, I>, K> =
    with(eighth).with(ninth)

fun <A, B, C, D, K : Security.Kind> Security<A, K>.with(
    second: Part<B, InRequest>,
    third: Part<C, InRequest>,
    fourth: Part<D, InRequest>,
): Security<Tuple4<A, B, C, D>, K> =
    with(second).with(third).with(fourth)

@JvmName("with2And3")
fun <A, B, C, D, E, K : Security.Kind> Security<Pair<A, B>, K>.with(
    third: Part<C, InRequest>,
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
): Security<Tuple5<A, B, C, D, E>, K> =
    with(third).with(fourth).with(fifth)

@JvmName("with3And3")
fun <A, B, C, D, E, F, K : Security.Kind> Security<Triple<A, B, C>, K>.with(
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
): Security<Tuple6<A, B, C, D, E, F>, K> =
    with(fourth).with(fifth).with(sixth)

@JvmName("with4And3")
fun <A, B, C, D, E, F, G, K : Security.Kind> Security<Tuple4<A, B, C, D>, K>.with(
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
): Security<Tuple7<A, B, C, D, E, F, G>, K> =
    with(fifth).with(sixth).with(seventh)

@JvmName("with5And3")
fun <A, B, C, D, E, F, G, H, K : Security.Kind> Security<Tuple5<A, B, C, D, E>, K>.with(
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
    eighth: Part<H, InRequest>,
): Security<Tuple8<A, B, C, D, E, F, G, H>, K> =
    with(sixth).with(seventh).with(eighth)

@JvmName("with6And3")
fun <A, B, C, D, E, F, G, H, I, K : Security.Kind> Security<Tuple6<A, B, C, D, E, F>, K>.with(
    seventh: Part<G, InRequest>,
    eighth: Part<H, InRequest>,
    ninth: Part<I, InRequest>,
): Security<Tuple9<A, B, C, D, E, F, G, H, I>, K> =
    with(seventh).with(eighth).with(ninth)

fun <A, B, C, D, E, K : Security.Kind> Security<A, K>.with(
    second: Part<B, InRequest>,
    third: Part<C, InRequest>,
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
): Security<Tuple5<A, B, C, D, E>, K> =
    with(second).with(third).with(fourth).with(fifth)

@JvmName("with2And4")
fun <A, B, C, D, E, F, K : Security.Kind> Security<Pair<A, B>, K>.with(
    third: Part<C, InRequest>,
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
): Security<Tuple6<A, B, C, D, E, F>, K> =
    with(third).with(fourth).with(fifth).with(sixth)

@JvmName("with3And4")
fun <A, B, C, D, E, F, G, K : Security.Kind> Security<Triple<A, B, C>, K>.with(
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
): Security<Tuple7<A, B, C, D, E, F, G>, K> =
    with(fourth).with(fifth).with(sixth).with(seventh)

@JvmName("with4And4")
fun <A, B, C, D, E, F, G, H, K : Security.Kind> Security<Tuple4<A, B, C, D>, K>.with(
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
    eighth: Part<H, InRequest>,
): Security<Tuple8<A, B, C, D, E, F, G, H>, K> =
    with(fifth).with(sixth).with(seventh).with(eighth)

@JvmName("with5And4")
fun <A, B, C, D, E, F, G, H, I, K : Security.Kind> Security<Tuple5<A, B, C, D, E>, K>.with(
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
    eighth: Part<H, InRequest>,
    ninth: Part<I, InRequest>,
): Security<Tuple9<A, B, C, D, E, F, G, H, I>, K> =
    with(sixth).with(seventh).with(eighth).with(ninth)

fun <A, B, C, D, E, F, K : Security.Kind> Security<A, K>.with(
    second: Part<B, InRequest>,
    third: Part<C, InRequest>,
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
): Security<Tuple6<A, B, C, D, E, F>, K> =
    with(second).with(third).with(fourth).with(fifth).with(sixth)

@JvmName("with2And5")
fun <A, B, C, D, E, F, G, K : Security.Kind> Security<Pair<A, B>, K>.with(
    third: Part<C, InRequest>,
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
): Security<Tuple7<A, B, C, D, E, F, G>, K> =
    with(third).with(fourth).with(fifth).with(sixth).with(seventh)

@JvmName("with3And5")
fun <A, B, C, D, E, F, G, H, K : Security.Kind> Security<Triple<A, B, C>, K>.with(
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
    eighth: Part<H, InRequest>,
): Security<Tuple8<A, B, C, D, E, F, G, H>, K> =
    with(fourth).with(fifth).with(sixth).with(seventh).with(eighth)

@JvmName("with4And5")
fun <A, B, C, D, E, F, G, H, I, K : Security.Kind> Security<Tuple4<A, B, C, D>, K>.with(
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
    eighth: Part<H, InRequest>,
    ninth: Part<I, InRequest>,
): Security<Tuple9<A, B, C, D, E, F, G, H, I>, K> =
    with(fifth).with(sixth).with(seventh).with(eighth).with(ninth)

fun <A, B, C, D, E, F, G, K : Security.Kind> Security<A, K>.with(
    second: Part<B, InRequest>,
    third: Part<C, InRequest>,
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
): Security<Tuple7<A, B, C, D, E, F, G>, K> =
    with(second).with(third).with(fourth).with(fifth).with(sixth).with(seventh)

@JvmName("with2And6")
fun <A, B, C, D, E, F, G, H, K : Security.Kind> Security<Pair<A, B>, K>.with(
    third: Part<C, InRequest>,
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
    eighth: Part<H, InRequest>,
): Security<Tuple8<A, B, C, D, E, F, G, H>, K> =
    with(third).with(fourth).with(fifth).with(sixth).with(seventh).with(eighth)

@JvmName("with3And6")
fun <A, B, C, D, E, F, G, H, I, K : Security.Kind> Security<Triple<A, B, C>, K>.with(
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
    eighth: Part<H, InRequest>,
    ninth: Part<I, InRequest>,
): Security<Tuple9<A, B, C, D, E, F, G, H, I>, K> =
    with(fourth).with(fifth).with(sixth).with(seventh).with(eighth).with(ninth)

fun <A, B, C, D, E, F, G, H, K : Security.Kind> Security<A, K>.with(
    second: Part<B, InRequest>,
    third: Part<C, InRequest>,
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
    eighth: Part<H, InRequest>,
): Security<Tuple8<A, B, C, D, E, F, G, H>, K> =
    with(second).with(third).with(fourth).with(fifth).with(sixth).with(seventh).with(eighth)

@JvmName("with2And7")
fun <A, B, C, D, E, F, G, H, I, K : Security.Kind> Security<Pair<A, B>, K>.with(
    third: Part<C, InRequest>,
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
    eighth: Part<H, InRequest>,
    ninth: Part<I, InRequest>,
): Security<Tuple9<A, B, C, D, E, F, G, H, I>, K> =
    with(third).with(fourth).with(fifth).with(sixth).with(seventh).with(eighth).with(ninth)

fun <A, B, C, D, E, F, G, H, I, K : Security.Kind> Security<A, K>.with(
    second: Part<B, InRequest>,
    third: Part<C, InRequest>,
    fourth: Part<D, InRequest>,
    fifth: Part<E, InRequest>,
    sixth: Part<F, InRequest>,
    seventh: Part<G, InRequest>,
    eighth: Part<H, InRequest>,
    ninth: Part<I, InRequest>,
): Security<Tuple9<A, B, C, D, E, F, G, H, I>, K> =
    with(second).with(third).with(fourth).with(fifth).with(sixth).with(seventh).with(eighth).with(ninth)
