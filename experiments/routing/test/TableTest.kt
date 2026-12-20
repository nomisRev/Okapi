package experiment

import http.Status
import kotlin.test.Test
import kotlin.test.assertEquals

class TableTest {
    /** Which route answers the request of each line, by its index. A line answered by an earlier one is shadowed by it. */
    private fun answers(name: String): List<Int> {
        val lines = table(name)
        val server = server(lines)
        return lines.map { line ->
            val response = server.now(line.request)
            assertEquals(Status.Ok, response.status, "$line")
            response.body.toString().let { body -> Regex("\\d+").find(body)!!.value.toInt() }
        }
    }

    @Test
    fun `every table builds and every request is answered`() {
        for (name in listOf("qualtrics", "twitter", "github")) {
            val lines = table(name)
            val shadowed = answers(name).withIndex().filter { (index, answer) -> index != answer }
            println("$name: ${lines.size} routes, ${shadowed.size} answered by another: " + shadowed.take(3).joinToString { (i, a) -> "${lines[i]} by ${lines[a]}" })
        }
    }
}
