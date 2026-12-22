package demo

import http.*
import kotlinx.coroutines.flow.toList

val wrongFile = form(Field.file("scan"))
val wrongQuery = form(Query.string("title"))
val wrongPlace: Part<String, InRequest> = Field.string("title")
val wrongHeader = multipart(Parts.Pair(Field.file("photo"), Header.string("X-Trace")))
val wrongMissing = Cases.UploadPart(title = Section.text("title"), attachment = Section.file("file"))
val wrongScalar = Cases.UploadPart(Section.text("title"), Section.text("copies"), Section.file("file"))
val wrongAttachment = Cases.UploadPart(Section.text("title"), Section.text("copies", Scalar.int), Section.text("file"))
val wrongOuter = upload.server { it.toList().toString() }
val wrongWhen = upload.server { it.fold("") { acc, part -> when (part) { is UploadPart.Title -> acc + part.value } } }
