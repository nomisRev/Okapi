package arena

import http.*
import http.Method.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// What HttpArena asks for: https://www.http-arena.com/docs/test-profiles. Each endpoint says which of its profiles call it.

@Serializable
data class Rating(val score: Int, val count: Int)

/** An item of `dataset.json`. */
@Serializable
data class Item(
    val id: Int,
    val name: String,
    val category: String,
    val price: Long,
    val quantity: Long,
    val active: Boolean,
    val tags: List<String>,
    val rating: Rating,
)

@Serializable
data class PricedItem(
    val id: Int,
    val name: String,
    val category: String,
    val price: Long,
    val quantity: Long,
    val active: Boolean,
    val tags: List<String>,
    val rating: Rating,
    val total: Long,
)

@Serializable
data class PricedItems(val items: List<PricedItem>, val count: Int)

@Parts
data class Sum(val a: Long, val b: Long)

@Parts
data class SumWithBody(val a: Long, val b: Long, val body: Long)

@Parts
data class ItemsQuery(val count: Int, val multiplier: Long)

@Parts
data class Reorder(val rotation: Long, val document: JsonElement)

/** An integer as `text/plain`. */
private val number: Body<Long> = text().transform({ it.trim().toLong() }, Long::toString)

private val sum = Parts.Sum(a = Query.long("a"), b = Query.long("b"))

/** baseline, limited-conn, uneven-con, latency-10k, latency-1m */
val baseline = Endpoint(GET, "baseline11", ok(number)) { sum }

/** baseline, whose requests are a mix of `GET` and `POST` */
val baselineWithBody = Endpoint(POST, "baseline11", ok(number)) {
    Parts.SumWithBody(a = Query.long("a"), b = Query.long("b"), body = number)
}

/** baseline-h2, baseline-h2c */
val baseline2 = Endpoint(GET, "baseline2", ok(number)) { sum }

/** async */
val delayed = Endpoint(GET, "delay" / Path.long("ms"), ok(number))

/** json, json-comp, json-tls, json-h2c */
val items = Endpoint(GET, "json" / Path.int("count"), ok(json<PricedItems>())) { count ->
    Parts.ItemsQuery(count = count, multiplier = Query.long("m").default(1))
}

/** json */
val reorder = Endpoint(POST, "json", ok(json<JsonElement>())) {
    Parts.Reorder(rotation = Query.long("k"), document = json())
}

/** 8gbit, and the attacks that send a body */
val echo = Endpoint(POST, "echo", ok(stream())) { stream() }

// The attacks on a parser. HttpArena sends JSON, a form and a multipart body to one path, and an endpoint reads one of them: `app` chooses.
// It sends compressed bodies too, as `application/octet-stream`. The library decompresses nothing, and that type is a 415 here.
val parse = Endpoint(POST, "parse", ok(text())) { json<JsonElement>() }
val parseForm = Endpoint(POST, "parse", ok(text())) { form(Field.string("a").nullable()) }
val parseMultipart = Endpoint(POST, "parse", ok(text())) { multipart(Field.string("a").nullable()) }

// The suites of conformance.

val spec = Endpoint(GET, "spec", ok(text()))
val specOptions = Endpoint(OPTIONS, "spec", ok(Header.string("Allow")))

/** Read whole, unlike [echo]: the answer comes after the body, so a body that never ends is not answered. */
val specEcho = Endpoint(POST, "spec", ok(bytes())) { bytes().optional() }

val specHeaders = Endpoint(GET, "spec/headers", ok(text()))
val specHeadersOfPost = Endpoint(POST, "spec/headers", ok(text()))
