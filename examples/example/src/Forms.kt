package example

import http.*
import http.Method.POST

@Parts
data class Draft(val title: String, val tags: List<String>, val note: String?)

@Parts
data class SaveDraft(val id: Int, val preview: Boolean, val draft: Draft)

@Parts
data class Submission(val title: String, val copies: Int?, val files: List<Upload>)

@Cases
sealed interface UploadPart {
    data class Title(val value: String) : UploadPart
    data class Copies(val count: Int) : UploadPart
    data class Attachment(val file: FilePart) : UploadPart
}

@Parts
data class ProjectUpload(val id: Int, val preview: Boolean, val parts: Multipart<UploadPart>)

object Forms {
    private val title = Scalar.string.length(1, 80)
    private val copies = Scalar.int.range(1..10)
    private val draft = form(Parts.Draft(
        title = Field("title", title),
        tags = Field.string("tag").list(max = 5),
        note = Field.string("note").nullable(),
    ))

    val saveDraft = Endpoint(POST, "projects" / Path.int("id").min(1) / "drafts", ok(text())) { id ->
        Parts.SaveDraft(id, Query.boolean("preview").default(false), draft)
    }

    private val uploadLimits = MultipartLimits(maxParts = 8, maxHeaderBytes = 4096)

    val submission = multipart(Parts.Submission(
        title = Field("title", title),
        copies = Field("copies", copies).nullable(),
        files = Field.file("file").byteSize(max = 8_000_000).list(min = 1, max = 3),
    ), limits = uploadLimits).limit(25_000_000)

    private val uploads = multipartStream(Cases.UploadPart(
        title = Section("title", title),
        copies = Section("copies", copies).maybe(),
        attachment = Section.file("file").byteSize(max = 8_000_000).occurs(min = 1, max = 3),
    ), limits = uploadLimits).limit(25_000_000)

    val uploadFiles = Endpoint(POST, "projects" / Path.int("id").min(1) / "files", ok(text())) { id ->
        Parts.ProjectUpload(id, Query.boolean("preview").default(false), uploads)
    }
}
