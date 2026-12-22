@file:OptIn(ExperimentalWasmJsInterop::class, kotlin.js.ExperimentalJsExport::class)

import http.*
import http.Method.GET
import http.Method.POST
import http.cloudflare.*
import kotlinx.serialization.Serializable

external interface Env : JsAny {
    val DB: D1Database
    val ART: R2Bucket
    val PRINTS: Queue
}

@Serializable
data class Draft(val title: String, val palette: Int)

@Serializable
data class Print(val id: Int, val title: String, val palette: Int, val ready: Int)

private val preview = Endpoint(GET, "preview", ok(text(MediaType.Image.Svg)), case(Status.BadRequest)) {
    Parts.Pair(Query.string("title"), Query.int("palette"))
}
private val order = Endpoint(POST, "prints", case(Status.Accepted, json<Print>()), case(Status.BadRequest)) {
    json<Draft>()
}
private val gallery = Endpoint(GET, "prints", ok(json<List<Print>>()))
private val art = Endpoint(GET, "art" / Path.int("id"), ok(stream(MediaType.Image.Svg)), case(Status.NotFound))
private val sheet = Endpoint(GET, "sheet", ok(stream(MediaType.Image.Svg)), case(Status.NotFound))
private val publish = Endpoint(POST, "sheet", noContent())

private fun valid(title: String, palette: Int) =
    title.isNotBlank() && title.length <= 24 && title.none { it.isISOControl() } && palette in palettes.indices

// Self-contained local demo. In a deployed app use migrations.
private suspend fun D1Database.init() {
    execute("""CREATE TABLE IF NOT EXISTS prints (
        id INTEGER PRIMARY KEY, title TEXT NOT NULL, palette INTEGER NOT NULL,
        ready INTEGER NOT NULL DEFAULT 0
    )""")
}

private suspend fun Env.publishSheet() {
    DB.init()
    val recent = DB.query<Print>("SELECT * FROM prints WHERE ready = 1 ORDER BY id DESC LIMIT 6")
    ART.put("sheet.svg", Content(contactSheet(recent)))
}

@JsExport
fun worker() = workerApp<Env> { env ->
    val db = env.DB
    queue("print-jobs", json<Int>()) { id ->
        // Repeated deliveries overwrite the same object with the same bytes.
        val print = db.query<Print>("SELECT * FROM prints WHERE id = ?", id).single()
        if (print.ready == 0) {
            env.ART.put("$id.svg", Content(poster(print)))
            db.execute("UPDATE prints SET ready = 1 WHERE id = ?", id)
        }
    }
    cron("0 18 * * *") {
        env.publishSheet()
        // The D1 insert and queue send are separate. Resubmit unfinished jobs on the daily run.
        val pending = db.query<Print>("SELECT * FROM prints WHERE ready = 0 ORDER BY id LIMIT 24")
        for (print in pending) env.PRINTS.send(print.id, json<Int>())
    }

    routes(
        preview.server { (title, palette) ->
            if (!valid(title, palette)) raise(Unit)
            poster(Print(0, title, palette, 0))
        },
        order.server { (title, palette) ->
            if (!valid(title, palette)) raise(Unit)
            db.init()
            val print = db.query<Print>(
                "INSERT INTO prints (title, palette) VALUES (?, ?) RETURNING *", title, palette
            ).single()
            env.PRINTS.send(print.id, json<Int>())
            print
        },
        gallery.server {
            db.init()
            db.query<Print>("SELECT * FROM prints ORDER BY id DESC LIMIT 24")
        },
        art.server { id -> env.ART.get("$id.svg")?.content?.chunks ?: raise(Unit) },
        sheet.server { env.ART.get("sheet.svg")?.content?.chunks ?: raise(Unit) },
        publish.server { env.publishSheet() },
    )
}

fun main() {}
