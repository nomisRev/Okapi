@file:OptIn(ExperimentalWasmJsInterop::class)

package http.cloudflare

import kotlin.js.Promise
import kotlinx.coroutines.await
import kotlinx.serialization.json.Json

external interface D1Database : JsAny

private fun array(): JsAny = js("[]")
private fun push(array: JsAny, value: JsAny?): Unit = js("void array.push(value)")
private fun prepare(db: D1Database, sql: String, args: JsAny): JsAny =
    js("db.prepare(sql).bind(...args)")
private fun changes(statement: JsAny): Promise<JsNumber> = js("statement.run().then(r => r.meta.changes)")
private fun results(statement: JsAny): Promise<JsString> =
    js("statement.all().then(r => JSON.stringify(r.results))")
private fun batch(db: D1Database, statements: JsAny): Promise<JsAny?> = js("db.batch(statements)")

private fun D1Database.statement(sql: String, values: Array<out Any?>): JsAny {
    val args = array()
    for (value in values) {
        val parameter = when (value) {
            null -> null
            is String -> value.toJsString()
            is Boolean -> value.toJsBoolean()
            is Int -> value.toJsNumber()
            is Double -> value.toJsNumber()
            is Long -> {
                require(value in -9007199254740991L..9007199254740991L) { "D1 cannot bind this Long exactly" }
                value.toDouble().toJsNumber()
            }
            else -> throw IllegalArgumentException("Unsupported D1 parameter type: ${value::class.simpleName}")
        }
        push(args, parameter)
    }
    return prepare(this, sql, args)
}

/** Bind values to SQL placeholders. Return the number of changes reported by D1. */
suspend fun D1Database.execute(sql: String, vararg values: Any?): Int =
    changes(statement(sql, values)).await<JsNumber>().toInt()

@PublishedApi
internal suspend fun D1Database.rows(sql: String, values: Array<out Any?>): String =
    results(statement(sql, values)).await<JsString>().toString()

@PublishedApi
internal val rowJson = Json { ignoreUnknownKeys = true }

/** Decode rows by column name. SQLite booleans are integer columns. */
suspend inline fun <reified A> D1Database.query(sql: String, vararg values: Any?): List<A> =
    rowJson.decodeFromString<List<A>>(rows(sql, values))

class D1Batch internal constructor(private val db: D1Database) {
    internal val statements = array()

    fun execute(sql: String, vararg values: Any?) {
        push(statements, db.statement(sql, values))
    }
}

/** Submit one D1 batch. Failure of any statement rolls the entire batch back. */
suspend fun D1Database.batch(build: D1Batch.() -> Unit) {
    batch(this, D1Batch(this).apply(build).statements).await<JsAny?>()
}
