package experiment

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

// Every candidate answers the same questions the same way, on the request that the benchmark copies.
// Where one does not, the test says so: that is a difference in behaviour, and not only in speed.

class CandidatesTest {
    // What a candidate answers, asked by a name as a string.
    private class Answers(val lower: String?, val upper: String?, val missing: String?, val accept: List<String>, val second: String)

    private fun <H> answers(candidate: Candidate<H>): Answers {
        val headers = candidate.copy(decoded())
        return Answers(
            candidate.first(headers, "content-type"), candidate.first(headers, "CONTENT-TYPE"), candidate.first(headers, "if-none-match"),
            candidate.all(headers, "accept"), candidate.fields(headers)[1].first,
        )
    }

    @Test
    fun `every candidate finds a header in any case`() {
        for (candidate in candidates) with(answers(candidate)) {
            assertEquals("application/json", lower, candidate.name)
            assertEquals("application/json", upper, candidate.name)
            assertNull(missing, candidate.name)
        }
    }

    @Test
    fun `every candidate keeps the values of a name in order`() {
        for (candidate in candidates) {
            assertEquals(listOf("application/json", "application/problem+json;q=0.9"), answers(candidate).accept, candidate.name)
        }
    }

    @Test
    fun `every candidate keeps a name as it came`() {
        for (candidate in candidates) assertEquals("User-Agent", answers(candidate).second, candidate.name)
    }

    @Test
    fun `every candidate does the same work in the benchmark`() {
        val scores = candidates.map { candidate -> score(candidate) }
        assertEquals(1, scores.toSet().size, candidates.map { it.name }.zip(scores).toString())
    }

    @Test
    fun `only a map loses the order between names that interleave`() {
        val interleaved = io.netty.handler.codec.http.DefaultHttpHeaders().add("A", "1").add("B", "2").add("a", "3")
        val orders = candidates.associate { it.name to order(it, interleaved) }
        assertEquals(listOf("A", "B", "a"), orders.getValue("flat"))
        assertEquals(listOf("A", "B", "a"), orders.getValue("pairs"))
        assertEquals(listOf("A", "B", "a"), orders.getValue("fields"))
        assertEquals(listOf("A", "A", "B"), orders.getValue("map"))
    }

    private fun <H> score(candidate: Candidate<H>): Int {
        val headers = candidate.copy(decoded())
        return candidate.lookup(headers) + candidate.write(candidate.respond("r-1"))
    }

    private fun <H> order(candidate: Candidate<H>, wire: io.netty.handler.codec.http.HttpHeaders) =
        candidate.fields(candidate.copy(wire)).map { it.first }
}
