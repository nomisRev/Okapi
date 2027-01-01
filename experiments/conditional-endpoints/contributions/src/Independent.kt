@file:OptIn(http.GeneratedApi::class)

package contributions

import current.contract.*
import fixed.*
import http.*
import http.cache.experiment.write.*
import kotlin.jvm.JvmName
import kotlinx.serialization.Serializable
import products.NewProduct
import products.Product

// One canonical codec per status. The arity depends on the fields present, not their order.
private val invalid = case(Status.BadRequest, text()).transform(::InvalidRequest, InvalidRequest::message)
private val large = case(Status.ContentTooLarge, text()).transform(::LargeRequest, LargeRequest::message)
private val media = case(Status.UnsupportedMediaType, text()).transform(::UnsupportedMedia, UnsupportedMedia::message)
private val missing = case(Status.PreconditionRequired, text())
    .transform(::MatchRequired, MatchRequired::message)
    .description("Supply the missing precondition and retry.")

class Codecs<A, R> internal constructor(val bad: Case<A>, val required: Case<R>)
val plain = Codecs(invalid, missing)

@Serializable data class InvalidFields(val issues: List<InputIssue>)
@Serializable data class MissingFields(val issues: List<InputIssue>)

val detailed = Codecs(
    case(Status.BadRequest, json<InvalidFields>()).fromProblems(::InvalidFields),
    case(Status.PreconditionRequired, json<MissingFields>()).fromProblems(::MissingFields),
)

// Covariance lets an explicit annotation widen Nothing to a marker. Refuse phantom errors.
private fun <K, I> EndpointInput<K, I>.checkCases(vararg cases: Case<*>) = apply {
    require(requestStatuses() == cases.map { it.status }) { "The inferred errors do not match the request parts." }
}

@JvmName("regularFields")
fun <K, I, A, R> Collected<K, I, Nothing, Nothing>.independent(format: Codecs<A, R>) =
    builder.checkCases(format.bad).errors(format.bad)

@JvmName("withMatch")
fun <K, I, A, R> Collected<K, I, Nothing, MissingMatch>.independent(format: Codecs<A, R>) =
    builder.checkCases(format.bad, format.required).errors(format.bad, format.required)

@JvmName("withPayload")
fun <K, I, A, R> Collected<K, I, PayloadErrors, Nothing>.independent(format: Codecs<A, R>) =
    builder.checkCases(format.bad, large, media).errors(format.bad, large, media)

@JvmName("withBoth")
fun <K, I, A, R> Collected<K, I, PayloadErrors, MissingMatch>.independent(format: Codecs<A, R>) =
    builder.checkCases(format.bad, large, media, format.required).errors(format.bad, large, media, format.required)

fun requiredFields() = Parts.RequiredMatch(ifMatch().input(), ifNoneMatch().optionalInput())
fun optionalFields() = Parts.WriteConditions(ifMatch().optionalInput(), ifNoneMatch().optionalInput(), dateInput())

private val put = Endpoint.put { "products" / long("id") }
private val payload = json<NewProduct>().limit(128).input()

private val rename = put.request { id -> Parts.Rename(id, requiredFields(), payload) }

val strict = rename.independent(plain)
    .errors(Status.PreconditionFailed)
    .returns(ok(json<Product>()))

val withDetails = rename.independent(detailed)
    .errors(Status.PreconditionFailed)
    .returns(ok(json<Product>()))

val permissive = put
    .request { id -> Parts.Edit(id, optionalFields(), payload) }
    .independent(plain)
    .errors(Status.PreconditionFailed)
    .returns(ok(json<Product>()))

// Deliberately use two different required headers that can both emit 428.
// This route exercises the decoder, not a recommended product edit policy.
private val many = Endpoint.put("batch")
    .request { Parts.Batch(ifMatch().input(), ifNoneMatch().input(), Header.int("Count").input(), payload) }
val batch = many.independent(plain).returns(Status.NoContent)
val batchDetails = many.independent(detailed).returns(Status.NoContent)
