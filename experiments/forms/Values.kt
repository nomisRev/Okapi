package demo

import http.*
import http.Method.POST
import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.*

@Parts
data class Scores(val id: Int, val scores: List<Int>, val label: String?, val note: String?)

val score = Scalar.int.range(0..100)
val scores = Endpoint(POST, "players" / Path.int("id").min(1) / "scores", ok(text())) { id ->
    Parts.Scores(
        id = id,
        scores = Query("score", score).list(min = 1, max = 5),
        label = Header.string("X-Label").length(1, 8).pattern("^[A-Z]+$").nullable(),
        note = text().length(max = 80).limit(1024).nullable(),
    )
}

private inline fun rejectedAt(location: In, name: String, run: () -> Any?) {
    val failure = runCatching { run() }.exceptionOrNull()
    check(failure is Rejected && failure.problems.any { it.location == location && it.name == name }) {
        "Expected rejection for $location $name, got $failure"
    }
}

private suspend fun checkRanges() {
    val limit: Part<Int?, InRequest> = Query.int("limit").range(1..100).nullable()
    val page = Endpoint(POST, "page", ok(text())) { limit }
    val app = HttpClient(routes(page.server { it?.toString() ?: "absent" }))
    val send = page.client(app)
    check(send(null) == "absent" && send(1) == "1" && send(100) == "100")
    val doc = limit.docs.single()
    check(!doc.required && doc.constraints == listOf(Constraint.Bounds(1, 100)))
    val raw = Endpoint(POST, "page", ok(text())) { Query.int("limit").list() }
    for (invalid in listOf(0, 101)) {
        rejectedAt(In.Query, "limit") { page.encode(invalid) }
        check(app(raw.encode(listOf(invalid))).status == Status.BadRequest)
    }
    check(app(raw.encode(listOf(1, 1))).status == Status.BadRequest)
    check(Scalar.long.range(1L..100L).parse("100") == 100L)
    check(Scalar.uint.range(1u..100u).parse("1") == 1u)
    check(Scalar.byte.min(1).max(100).parse("1") == 1.toByte())
    check(Scalar.short.min(1).max(100).parse("100") == 100.toShort())
    check(Scalar.int.range(42..42).parse("42") == 42)
    check(Scalar.double.range(0.0..1.0).parse("-0.0") == 0.0)
    check(Scalar.float.min(0f).max(1f).parse("-0.0") == 0f)
    check(runCatching { Scalar.double.range(0.0..Double.NaN) }.isFailure)
    println("Nullable parameters and inclusive ranges passed omitted, duplicate, boundary and numeric type checks.")
}

suspend fun checkValues() {
    checkRanges()
    val app = HttpClient(routes(scores.server { it.toString() }))
    val valid = Scores(42, listOf(0, 100), "TEAM", "ok")
    val missing = valid.copy(label = null, note = null)
    for (sample in listOf(valid, missing)) check(scores.client(app)(sample) == sample.toString())
    val wire = scores.encode(valid)
    check(app(wire.copy(path = listOf("players", "0", "scores"))).status == Status.NotFound)
    rejectedAt(In.Path, "id") { scores.encode(valid.copy(id = 0)) }
    rejectedAt(In.Query, "score") { scores.encode(valid.copy(scores = listOf(-1))) }
    rejectedAt(In.Query, "score") { scores.encode(valid.copy(scores = emptyList())) }
    rejectedAt(In.Query, "score") { scores.encode(valid.copy(scores = List(6) { 0 })) }
    rejectedAt(In.Header, "X-Label") { scores.encode(valid.copy(label = "wrong")) }
    rejectedAt(In.Body, "body") { scores.encode(valid.copy(note = "a".repeat(81))) }
    val raw = Endpoint(POST, "raw", ok(text())) { Query.int("score").list() }
    val bad = wire.copy(query = raw.encode(listOf(101, -1)).query, headers = ["X-Label" to "bad"])
    val response = app(bad)
    check(response.status == Status.BadRequest)
    val errors = response.body.decodeToString()
    check("score" in errors && "X-Label" in errors)
    check(app(wire.copy(query = raw.encode(emptyList()).query)).status == Status.BadRequest)
    val docs = scores.input.docs
    check(docs.single { it.name == "score" }.constraints == listOf(Constraint.Bounds(0, 100)))
    check(docs.single { it.name == "X-Label" }.constraints.size == 2)
    check(docs.single { it.location == In.Body }.limit == 1024L)
    check(runCatching { Query.int("n").min(1).default(0) }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { Query.int("n").range(5..1) }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { Query.string("x").pattern("[") }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { Scalar.double.min(0.0).parse("NaN") }.isFailure)
    check(Scalar.uint.max(10u).parse("10") == 10u)
    val one = Scalar.string.length(1, 1)
    check(one.parse("😀") == "😀")
    check(runCatching { one.parse("e\u0301") }.isFailure)
    check(Scalar.string.pattern("bc").parse("abcd") == "abcd")
    val seconds = Query.long("s").min(1L).max(5L).transform({ it.toString() }, String::toLong)
    rejectedAt(In.Query, "s") { seconds.write("0", Outgoing()) }
    check(seconds.docs.single().constraints == listOf(Constraint.Bounds(1L, 5L)))
    val tags = Query.string("tag").length(1, 8).set(min = 2)
    rejectedAt(In.Query, "tag") { tags.write(setOf("tag"), Outgoing()) }
    val note = Endpoint(POST, "note", ok(text())) {
        form(Field.string("note").length(1, 8).pattern("^a").nullable())
    }
    val forms = HttpClient(routes(note.server { it ?: "absent" }))
    check(note.client(forms)(null) == "absent")
    check(forms(note.encode("a").copy(body = Content("note=b"))).status == Status.BadRequest)
    val body = json<List<Int>>().size(1, 3).validate("positive items") { values -> values.all { it > 0 } }
    rejectedAt(In.Body, "body") { body.write(emptyList(), Outgoing()) }
    rejectedAt(In.Body, "body") { body.write(listOf(0), Outgoing()) }
    val echo = Endpoint(POST, "echo", ok(body)) { body }
    check(echo.client(HttpClient(routes(echo.server { it })))(listOf(1, 2)) == listOf(1, 2))
    val badOutput = HttpClient(routes(echo.server { emptyList() }))
    rejectedAt(In.Body, "body") { echo.client(badOutput)(listOf(1)) }
    val binary = ByteString(ByteArray(3))
    rejectedAt(In.Body, "body") { bytes().byteSize(max = 2).write(binary, Outgoing()) }
    val binaryStream = Endpoint(POST, "binary", ok(text())) { stream().byteSize(max = 5) }
    rejectedAt(In.Body, "body") { binaryStream.encode(flowOf(binary, binary)).body.toByteString() }
    val framed = Endpoint(POST, "lines", ok(text())) { json.lines<Int>().items(1, 2) { it > 0 } }
    val lines = HttpClient(routes(framed.server { it.toList().toString() }))
    val request = framed.encode(flowOf(1, 2))
    check(lines(request).body.decodeToString() == "[1, 2]")
    check(lines(request.copy(body = Content("1\n2\n3\n"))).status == Status.BadRequest)
    check(lines(request.copy(body = Content("-1\n"))).status == Status.BadRequest)
    rejectedAt(In.Body, "body") { framed.encode(emptyFlow()).body.toByteString() }
    val upload = Endpoint(POST, "files", ok(text())) {
        multipartStream(Cases.UploadPart(
            Section.string("title").maybe(),
            Section.int("copies").maybe(),
            Section.file("file").byteSize(1, 5).occurs(1, 3),
        ))
    }
    val ignoreFiles = HttpClient(routes(upload.server { incoming -> incoming.forEachPart {}; "ok" }))
    val huge = Section("file", null, null, flowOf(binary, binary))
    check(ignoreFiles(transfer.encode(Multipart(huge)).copy(path = listOf("files"))).status == Status.ContentTooLarge)
    val tooBig = UploadPart.Attachment(FilePart(null, null, huge.bytes))
    rejectedAt(In.Field, "file") { upload.encode(Multipart(tooBig)).body.toByteString() }
    val bounded = Field.file("file").byteSize(max = 2).list(1, 3)
    rejectedAt(In.Field, "file") { bounded.write(listOf(Upload(null, null, binary)), Outgoing()) }
    println("Value rules passed path matching, query lists, headers, bodies, forms, defaults, transforms, streams and Unicode.")
}
