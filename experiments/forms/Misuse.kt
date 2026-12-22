package demo

import http.*
import kotlinx.coroutines.flow.toList

val wrongFile = form(Field.file("scan"))
val wrongQuery = form(Query.string("title"))
val wrongPlace: Part<String, InRequest> = Field.string("title")
val wrongHeader = multipart(Parts.Pair(Field.file("photo"), Header.string("X-Trace")))
val wrongMissing = Cases.UploadPart(title = Section.string("title"), attachment = Section.file("file"))
val wrongScalar = Cases.UploadPart(Section.string("title"), Section.string("copies"), Section.file("file"))
val wrongAttachment = Cases.UploadPart(Section.string("title"), Section.int("copies"), Section.string("file"))
val wrongNullable: SectionCodec<Int?> = Section.int("copies").occurs(0, 1)
val wrongList: SectionCodec<List<FilePart>> = Section.file("file").occurs(1, 3)
val wrongBoth = Section.file("file").nullable().list(min = 1, max = 3)
val wrongBounded = Field.file("file").nullable().list(min = 1, max = 3)
val wrongLength = Header.int("x").length(1, 3)
val wrongPattern = Query.int("count").pattern("abc")
val wrongRange = Path.int("id").min("one")
val wrongCapture = Path.string("slug").nullable()
val wrongOuter = upload.server { it.toList().toString() }
val wrongWhen = upload.server { it.fold("") { acc, part -> when (part) { is UploadPart.Title -> acc + part.value } } }
