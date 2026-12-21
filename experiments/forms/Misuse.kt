package demo

import http.*

val wrongFile = form(Field.file("scan"))
val wrongQuery = form(Query.string("title"))
val wrongPlace: Part<String, InRequest> = Field.string("title")
val wrongHeader = multipart(Parts.Pair(Field.file("photo"), Header.string("X-Trace")))
