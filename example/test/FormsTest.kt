package example

import http.*
import http.Method.POST
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlin.test.*

class FormsTest {
    private val bounded = Endpoint(POST, "projects" / Path.int("id") / "files", ok(text())) { id ->
        Parts.Triple(id, Query.boolean("preview").default(false), Forms.submission)
    }
    private val file = Upload("scan.bin", MediaType.Application.OctetStream, ByteString(byteArrayOf(0, -1, 13, 10)))
    private val attachment = UploadPart.Attachment(FilePart(file.filename, file.mediaType, flowOf(file.bytes)))

    @Test
    fun `a generated form record combines with a capture and a query default`() = runTest {
        val save = Forms.saveDraft
        val input = SaveDraft(42, false, Draft("A + B", listOf("", "a", "a"), null))
        assertEquals("/projects/42/drafts", save.encode(input).target())
        val client = HttpClient(routes(save.server { assertEquals(input, it); it.draft.title }))
        assertEquals("A + B", save.client(client)(input))
        assertFailsWith<Rejected> { save.encode(input.copy(draft = input.draft.copy(title = ""))) }
    }

    @Test
    fun `a streaming client can send the file first to a bounded server`() = runTest {
        val client = HttpClient(routes(bounded.server { [id, preview, submission] ->
            assertEquals(42, id)
            assertTrue(preview)
            assertEquals(Submission("Title", 2, listOf(file, file)), submission)
            "saved"
        }))
        val parts = Multipart(attachment, UploadPart.Title("Title"), UploadPart.Copies(2), attachment)
        assertEquals("saved", Forms.uploadFiles.client(client)(ProjectUpload(42, true, parts)))
    }

    @Test
    fun `a bounded client omits the nullable value and a typed server gets no callback for it`() = runTest {
        val client = HttpClient(routes(Forms.uploadFiles.server { [id, preview, parts] ->
            parts.fold("$id/$preview") { result, part ->
                when (part) {
                    is UploadPart.Title -> "$result/${part.value}"
                    is UploadPart.Copies -> "$result/${part.count}"
                    is UploadPart.Attachment -> {
                        assertEquals(file.bytes, Content(part.file.bytes).toByteString())
                        "$result/${part.file.filename}"
                    }
                }
            }
        }))
        val value = Triple(42, false, Submission("Title", null, listOf(file)))
        assertEquals("42/false/Title/scan.bin", bounded.client(client)(value))
    }

    @Test
    fun `the typed and bounded bodies document the same names and bounds`() {
        val body = Forms.uploadFiles.input.docs.single { it.location == In.Body }
        assertTrue(body.streamed && body.fields.last().streamed)
        val fields = Forms.submission.docs.single().fields
        assertEquals(listOf("title", "copies", "file"), fields.map { it.name })
        assertEquals(listOf(true, false, true), fields.map { it.required })
        fun describe(doc: Doc) = listOf(doc.name, doc.type, doc.required, doc.constraints, doc.occurrences, doc.file)
        assertEquals(fields.map(::describe), body.fields.map(::describe))
    }
}
