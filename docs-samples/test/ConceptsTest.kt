package samples.concepts

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** What docs/endpoint-as-a-value.md says each sample does. */
class ConceptsTest {
    @Test
    fun `the client encodes the input as a request`() {
        assertEquals(
            "Request(method=GET, path=[users], query=[q=ada, page=2], headers=[Accept: application/json], body=Empty, origin=null)",
            request.toString(),
        )
    }

    @Test
    fun `describe tells what the endpoint reads and answers`() {
        assertEquals("GET /users\n  query q: string\n  query page: integer (optional)\n  -> 200 body: application/json", search.describe())
    }

    @Test
    fun `the OpenAPI document has every path once`() {
        assertContains(document, "\"/users/{id}\"")
        assertContains(document, "\"operationId\": \"getUsersId\"")
        assertContains(document, "\"/users\"")
    }

    @Test
    fun `each standalone schema includes its own definitions`() {
        assertContains(userInput, "\$defs")
        assertContains(userOutput, "definitions")
    }
}
