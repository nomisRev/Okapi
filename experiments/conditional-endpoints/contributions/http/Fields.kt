package http

import http.cache.EntityTags
import http.cache.experiment.write.TagPart
import http.cache.experiment.write.ifUnmodifiedSince
import kotlin.time.Instant

// Phantom markers. The union of Nothing and a marker is that marker.
// The ordinary 400 is common to every checked non-path input in this experiment.
sealed interface PayloadErrors
sealed interface MissingMatch

// Deliberately separate from Part. Passing this to a legacy constructor must not erase the errors.
class InputField<A, out B : PayloadErrors, out M : MissingMatch> @GeneratedApi constructor(
    @property:GeneratedApi val part: Part<A, InRequest>,
)

@OptIn(GeneratedApi::class)
fun <A> Body<A>.input(): InputField<A, PayloadErrors, Nothing> = InputField(this)

@OptIn(GeneratedApi::class)
fun TagPart.input(): InputField<EntityTags, Nothing, MissingMatch> = InputField(this)

@OptIn(GeneratedApi::class)
fun TagPart.optionalInput(): InputField<EntityTags?, Nothing, Nothing> = InputField(optional())

@OptIn(GeneratedApi::class)
fun dateInput(): InputField<Instant?, Nothing, Nothing> = InputField(ifUnmodifiedSince())

@OptIn(GeneratedApi::class)
fun <A> Parameter<A, Anywhere>.input(): InputField<A, Nothing, Nothing> = InputField(this)

@OptIn(GeneratedApi::class)
fun <A, Z, B : PayloadErrors, M : MissingMatch> InputField<A, B, M>.transform(
    to: (A) -> Z, from: (Z) -> A,
): InputField<Z, B, M> = InputField(part.transform(to, from))

// Capture inferred marker types invariantly before choosing a builder. This prevents
// the optional and required overloads from both being applicable at the next call.
class Collected<K, I, B : PayloadErrors, M : MissingMatch> internal constructor(
    @property:GeneratedApi val builder: EndpointInput<K, I>,
)

@OptIn(GeneratedApi::class)
fun <K, I, B : PayloadErrors, M : MissingMatch> EndpointStart<K>.request(
    block: () -> InputField<I, B, M>,
): Collected<K, I, B, M> = Collected(parameters { block().part })

@OptIn(GeneratedApi::class)
fun <K, A, I, B : PayloadErrors, M : MissingMatch>
    EndpointPath<K, (Part<A, InRequest>) -> Part<*, InRequest>, A>.request(
    block: (InputField<A, Nothing, Nothing>) -> InputField<I, B, M>,
): Collected<K, I, B, M> = Collected(parameters { id -> block(InputField(id)).part })
