package example

import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Wrong uses of the API, and what the compiler says about each: the snippets are compiled against this module
 * with the Kotlin compiler and the checker, and the message is part of the test. A use that should compile is in `right`.
 */
class MisuseTest {
    private class Use(val name: String, val code: String, val messages: List<String>)

    private val uses = ArrayList<Use>()

    private fun wrong(name: String, vararg messages: String, code: () -> String) {
        uses += Use(name, code(), messages.toList())
    }

    private fun right(name: String, code: () -> String) {
        uses += Use(name, code(), [])
    }

    init {
        // ───────────── records: `Parts.TheClass(…)` ─────────────

        right("a record, as it should be") {
            """
            val x = Endpoint(PUT, "users" / Path.int("id"), saved, apiError) { id ->
                Parts.SaveUser(id = id, ifMatch = Header.string("If-Match").optional(), user = json())
            }
            """
        }
        wrong("a property is left out, even one with a default", "no value passed for parameter 'ifMatch'") {
            """val x = Endpoint(PUT, "users" / Path.int("id"), saved, apiError) { id -> Parts.SaveUser(id = id, user = json()) }"""
        }
        wrong(
            "a property that can be null gets a part that cannot be absent",
            "actual type is 'Parameter<String, Anywhere>', but 'Part<String?, InRequest>' was expected",
        ) {
            """
            val x = Endpoint(PUT, "users" / Path.int("id"), saved, apiError) { id ->
                Parts.SaveUser(id = id, ifMatch = Header.string("If-Match"), user = json())
            }
            """
        }
        wrong("a body of another type", "actual type is 'Body<User>', but 'Part<NewUser, InRequest>' was expected") {
            """
            val x = Endpoint(PUT, "users" / Path.int("id"), saved, apiError) { id ->
                Parts.SaveUser(id = id, ifMatch = Header.string("If-Match").optional(), user = json<User>())
            }
            """
        }
        wrong("a capture of another type", "actual type is 'Part<String, InRequest>', but 'Part<Int, Anywhere>' was expected") {
            """
            val x = Endpoint(PUT, "users" / Path.string("id"), saved, apiError) { id ->
                Parts.SaveUser(id = id, ifMatch = Header.string("If-Match").optional(), user = json())
            }
            """
        }
        wrong("a part where a record is expected", "actual type is 'Parameter<Int, InRequest>', but 'Part<Page, Anywhere>' was expected") {
            """val x = Parts.Search(text = json(), page = Query.int("page"))"""
        }
        wrong("a class without @Parts", "unresolved reference 'User'") {
            """val x = Parts.User(id = Query.int("id"), name = Query.string("name"))"""
        }
        wrong("the function behind the generated ones, called by hand", "this is called by generated code. Annotate the class with @Parts or @Cases and call the generated function.") {
            """val x = record<Page, InRequest>("Page", listOf("number"), listOf(Query.int("page")), { arrayOf(it.number) }) { Page(it[0] as Int) }"""
        }

        // ───────────── a path and its block ─────────────

        wrong("a capture that did not come through the block", "actual type is 'Capture<Int>', but 'Part<Int, Anywhere>' was expected") {
            """val x = Parts.SaveUser(id = Path.int("id"), ifMatch = Header.string("If-Match").optional(), user = json())"""
        }
        wrong("a path with a capture and an input that does not take it", "none of the following candidates is applicable") {
            """val x = Endpoint(PUT, "users" / Path.int("id"), json<NewUser>(), ok(json<User>()))"""
        }
        right("two or three captures and no block: the input is a pair or a triple") {
            """
            val repository = "repos" / Path.string("owner") / Path.string("name")
            val x: suspend (Pair<String, String>) -> String = Endpoint(GET, repository, ok(json<String>())).client(HttpClient(routes()))
            val y: suspend Raise<ApiError>.(Triple<String, String, Int>) -> String =
                Endpoint(GET, repository / "issues" / Path.int("number"), ok(json<String>()), apiError).client(HttpClient(routes()))
            """
        }
        right("four captures and no block give an Arrow tuple") {
            """val x: Endpoint<arrow.core.Tuple4<Int, Int, Int, Int>, Nothing, String> = Endpoint(GET, "a" / Path.int("a") / Path.int("b") / Path.int("c") / Path.int("d"), ok(json<String>()))"""
        }
        right("a path under a prefix keeps its captures") {
            """
            val x: suspend Raise<ApiError>.(Int) -> User = Endpoint(GET, "api/v1" / UserApi.user, ok(json<User>()), apiError).client(HttpClient(routes()))
            val y = Endpoint(PUT, "api" / UserApi.user / "name", ok(json<User>())) { id -> Parts.Pair(id, json<NewUser>()) }
            """
        }
        wrong("a prefix that is not a string", "actual type is 'Path1<Int>', but 'String' was expected") {
            """val x = UserApi.user / UserApi.user"""
        }
        wrong(
            "a block that takes fewer captures than the path has",
            "actual type is '(Part<String, InRequest>) -> Part<Any?, InRequest>', but '(Part<String, InRequest>, Part<String, InRequest>) -> Part<Any?, InRequest>' was expected",
        ) {
            """
            val x = Endpoint(GET, "repos" / Path.string("owner") / Path.string("name"), ok(json<String>())) { owner ->
                Parts.Pair(owner, Query.int("page"))
            }
            """
        }
        wrong("a block that takes a capture of a path without one", "none of the following candidates is applicable") {
            """val x = Endpoint(GET, "users", ok(json<String>())) { id -> Parts.Pair(id, Query.int("page")) }"""
        }
        right("a path without a capture: the block takes nothing") {
            """
            val x = Endpoint(POST, "users", created(json<User>()), apiError) { json<NewUser>() }
            val y: suspend (Page) -> List<User> = Endpoint(GET, "users", ok(json<List<User>>())) { paging }.client(HttpClient(routes()))
            """
        }
        wrong("the block before the responses", "none of the following candidates is applicable") {
            """val x = Endpoint(PUT, "users" / Path.int("id"), { id -> Parts.Pair(id, json<NewUser>()) }, ok(json<User>()), apiError)"""
        }
        right("nine captures") {
            """
            val nine = "a" / Path.int("a") / Path.int("b") / Path.int("c") / Path.int("d") / Path.int("e") /
                Path.int("f") / Path.int("g") / Path.int("h") / Path.int("i")
            val x = Endpoint(GET, nine, ok(json<String>())) { a, b, c, d, e, f, g, h, i ->
                Parts.Pair(Parts.Triple(a, b, c), Parts.Pair(Parts.Triple(d, e, f), Parts.Triple(g, h, i)))
            }
            val y: suspend (Pair<Triple<Int, Int, Int>, Pair<Triple<Int, Int, Int>, Triple<Int, Int, Int>>>) -> String = x.client(HttpClient(routes()))
            """
        }
        wrong("ten captures", "A path has at most nine captures. Open an issue if you need more path parameters.") {
            """
            val x = "a" / Path.int("a") / Path.int("b") / Path.int("c") / Path.int("d") / Path.int("e") /
                Path.int("f") / Path.int("g") / Path.int("h") / Path.int("i") / Path.int("j")
            """
        }

        // ───────────── parts ─────────────

        wrong("an optional capture", "Only a query parameter, a header, a field or a body can be optional.") {
            """val x = Endpoint(GET, "users" / Path.int("id"), ok(json<User>())) { id -> id.optional() }"""
        }
        wrong("optional twice", "Only a query parameter, a header, a field or a body can be optional.") {
            """val x = Query.int("page").optional().optional()"""
        }
        wrong("a default on what is already optional", "Only a query parameter, a header or a text field can have a default, and it comes in place of optional().") {
            """val x = Query.int("page").optional().default(1)"""
        }
        wrong("a default of another type", "actual type is 'String', but 'Int' was expected") {
            """val x: Part<Int, InRequest> = Query.int("page").default("1")"""
        }

        wrong("a file in a URL encoded form", "InForm") {
            """val x = form(Field.file("scan"))"""
        }
        wrong("a query parameter inside a form", "InForm") {
            """val x = form(Query.string("title"))"""
        }
        wrong("a field outside a form", "InRequest") {
            """val x: Part<String, InRequest> = Field.string("title")"""
        }
        wrong("a header inside multipart", "InMultipart") {
            """val x = multipart(Parts.Pair(Field.file("scan"), Header.string("X-Name")))"""
        }
        wrong("an absent section never delivers null", "SectionCodec<Int?>") {
            """val x: SectionCodec<Int?> = Section.int("copies").maybe()"""
        }
        wrong("a repeated section delivers one file at a time", "SectionCodec<List<FilePart>>") {
            """val x: SectionCodec<List<FilePart>> = Section.file("file").occurs(1, 3)"""
        }
        wrong("maybe twice on a section", "unresolved reference 'maybe' on receiver of type 'SectionCodec<Int>'") {
            """val x = Section.int("x").maybe().maybe()"""
        }
        wrong("a count on a section that is already maybe", "unresolved reference 'occurs' on receiver of type 'SectionCodec<Int>'") {
            """val x = Section.int("x").maybe().occurs(1, 3)"""
        }
        wrong("nullable twice", "none of the following candidates is applicable") {
            """val x = Query.int("x").nullable().nullable()"""
        }
        wrong("nullable belongs to fields and not to sections", "none of the following candidates is applicable") {
            """val x = Section.int("x").nullable()"""
        }
        wrong("maybe belongs only to sections", "unresolved reference 'maybe'") {
            """val x = Field.file("file").maybe()"""
        }
        wrong("a nullable file cannot also be repeated", "list") {
            """val x = Field.file("file").nullable().list()"""
        }
        wrong("a case requires its declared scalar", "none of the following candidates is applicable") {
            """val x = Cases.UploadPart(Section.string("title"), Section.string("copies"), Section.file("file"))"""
        }
        wrong("sections cannot escape their callback through Flow operators", "none of the following candidates is applicable") {
            """val x = Forms.uploadFiles.server { it.parts.toList().toString() }"""
        }

        right("constraints preserve the part until absence or repetition is chosen") {
            """
            val scores: Part<List<Int>, InRequest> = Query.int("score").range(0..100).list(1, 5)
            val label: Part<String?, Anywhere> = Header.string("X-Label").length(1, 8).pattern("abc").nullable()
            val note = text().length(max = 80).limit(1024).nullable()
            val lines = json.lines<Int>().items(1, 3) { it > 0 }
            val raw = stream().byteSize(max = 1024)
            """
        }
        wrong("a long range on an integer", "actual type is 'LongRange', but 'ClosedRange<Int>' was expected") {
            """val x = Query.int("limit").range(1L..100L)"""
        }
        wrong("a pattern on an integer", "receiver type mismatch") {
            """val x = Header.int("X-Retries").pattern("[0-9]")"""
        }
        wrong("a capture cannot be absent", "none of the following candidates is applicable") {
            """val x = Path.int("id").nullable()"""
        }
        wrong("raw chunks cannot be counted as items", "unresolved reference 'items' on receiver of type 'RawStream'") {
            """val x = stream().items(max = 3)"""
        }
        wrong("framed items cannot be counted as raw bytes", "receiver type mismatch", "FramedStream<Int>") {
            """val x = json.lines<Int>().byteSize(max = 3)"""
        }

        // ───────────── bodies: formats and streams ─────────────

        right("a format of the API, text, bytes and the three kinds of stream") {
            """
            val problem = Format(MediaType.Application.ProblemJson, kotlinx.serialization.json.Json { ignoreUnknownKeys = true })
            val wire = json or problem
            val upload = Endpoint(PUT, "files" / Path.string("name"), ok(wire<User>()), case(Status.UnprocessableContent, problem<NewUser>())) { name ->
                Parts.Pair(name, stream(MediaType.Application.Zip))
            }
            val csv = Endpoint(GET, "users.csv", ok(text(MediaType.Text.Csv)))
            val icon = Endpoint(GET, "icon", ok(bytes(MediaType.Image.Png).limit(64 * 1024)))
            val watch = Endpoint(GET, "watch", ok(problem.events<User>()))
            val load = Endpoint(POST, "load", ok(json<Int>())) { json.lines<NewUser>() }
            val served = routes(
                upload.server { (name, bytes) -> User(bytes.count(), name) },
                watch.server { flowOf(User(1, "Ada")) },
                load.server { users -> users.count() },
            )
            val watching = watch.client(HttpClient(served))
            suspend fun first(): User = watching { users -> users.first() }
            """
        }
        // A response that is a stream is read in a block, and the type of its client says so.
        wrong("the client of a stream taken for a function that returns the stream", "initializer type mismatch") {
            """val x: suspend () -> Flow<User> = UserApi.export.client(HttpClient(routes()))"""
        }
        wrong("the client of a stream called without the block that reads it", "no value passed for parameter 'block'") {
            """suspend fun x(): List<User> = UserApi.export.client(HttpClient(routes()))().toList()"""
        }
        // A handler is not a client: a client is what reads a response to its end, or gives it to a block.
        wrong("a handler where a client is expected", "but 'HttpClient' was expected") {
            """val x = UserApi.list.client(routes())"""
        }
        wrong("a list where the response is a stream", "return type mismatch: expected 'Flow<User>', actual 'List<User>'") {
            """val x = UserApi.export.server { listOf(User(1, "Ada")) }"""
        }
        // Only a format of text has lines: the two functions named `lines` are listed, with `TextFormat` as their receiver.
        wrong("the lines of two formats together", "none of the following candidates is applicable") {
            """val x = ok((json or json).lines<User>())"""
        }
        wrong("an optional stream", "Only a query parameter, a header, a field or a body can be optional.") {
            """val x = Endpoint(POST, "load", ok(json<Int>())) { json.lines<NewUser>().optional() }"""
        }
        wrong("a body as text where a message has it as content", "actual type is 'String', but 'Content' was expected") {
            """val x = Request(POST, listOf("users"), body = "{}")"""
        }

        right("the original Path block type and a fluent declaration share a path") {
            """
            val user = Path { "users" / int("id") }
            val old: Path<(Part<Int, InRequest>) -> Part<*, InRequest>> = user
            val read = Endpoint(GET, old, ok(json<User>())) { id -> id }
            val update: Endpoint1<InputPresent, Pair<Int, NewUser>, ApiError, User> by Endpoint.post(user)
                .parameters { id -> Parts.Pair(id, json<NewUser>()) }.errors(apiError).returns(ok(json<User>()))
            """
        }
        wrong("a fluent capture left out", "the capture 'key' is not used") {
            """val x = Endpoint.post { "holds" / int("key") }.parameters { json<NewUser>() }.returns(case(Status.NoContent))"""
        }
        wrong("a fluent capture used twice", "the capture 'id' is used more than once") {
            """val x = Endpoint.get("users" / Path.int("id")).parameters { id -> Parts.Pair(id, id) }.returns(case(Status.NoContent))"""
        }
        wrong("a fluent path used out of order", "this parameter is named 'name', but it takes the capture 'owner'") {
            """
            val repo = Path { "repos" / string("owner") / string("name") }
            val x = Endpoint.get(repo).id("read").parameters { name, owner -> Parts.Pair(name, owner) }.returns(case(Status.NoContent))
            """
        }
        wrong("a fluent response with a stream inside needs a block", "a part of this response is a stream") {
            """
            val download by Endpoint.get { "files" / string("name") }.returns(ok(Parts.Pair(Header.string("X-Name"), stream())))
            val x = download.client(HttpClient(routes()))
            """
        }
        right("fluent declarations infer the input, error and output") {
            """
            val health: Endpoint0<InputAbsent, Unit, Status.NoContent> = Endpoint.get("health").returns(Status.NoContent)
            val save: Endpoint1<InputPresent, NewUser, ApiError, User> = Endpoint.post("users")
                .parameters { json<NewUser>() }.errors(apiError).returns(created(json<User>()))
            """
        }
        wrong("a fluent declaration needs a success response", "none of the following candidates is applicable") {
            """val x = Endpoint.get("health").server { }"""
        }
        wrong("the request is already declared", "receiver type mismatch", "EndpointInput<PublicAccess, Int>") {
            """val x = Endpoint.post("users").parameters { json<Int>() }.parameters { json<User>() }"""
        }
        wrong("a numeric success status", "A status is a Status") {
            """val x = Endpoint.get("health").returns(204)"""
        }
        wrong("a numeric error status", "A status is a Status") {
            """val x = Endpoint.post("users").errors(409).returns(Status.Created)"""
        }
        wrong("a body in a fluent 204", "a response of Status.NoContent has no body") {
            """val x = Endpoint.get("health").returns(case(Status.NoContent, json<User>()))"""
        }

        right("independent builder errors preserve explicit Unit and no-input signatures") {
            """
            val none = Endpoint.get("none").returns(Status.NoContent)
            val unit = Endpoint.get("unit").parameters { fixed(Unit) }.returns(Status.NoContent)
            val missing = case(Status.NotFound)
            val conflict = case(Status.Conflict, json<Int>())
            val prefix = errors(missing, conflict)
            val endpoint = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized)
                .post("save").parameters { fixed(Unit) }.errors(prefix).errors(Status.Gone).returns(Status.NoContent)
            val http = HttpClient(routes())
            val noArg: suspend () -> Status.NoContent = none.client(http)
            val unitArg: suspend (Unit) -> Status.NoContent = unit.client(http)
            val secured: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Int>, Raise<Status.Gone>) (Unit) -> Status.NoContent = endpoint.client(http)
            """
        }
        wrong("an explicit Unit client cannot become a no-argument call", "type mismatch") {
            """val call: suspend () -> Status.NoContent = Endpoint.get("unit").parameters { fixed(Unit) }.returns(Status.NoContent).client(HttpClient(routes()))"""
        }
        wrong("an independent error context must be handled by the caller", "no context argument") {
            """
            val endpoint = Endpoint.get("read").errors(Status.NotFound, Status.Gone).returns(Status.NoContent)
            suspend fun call() { endpoint.client(HttpClient(routes()))() }
            """
        }
        right("recovering only one error leaves the other context in the signature") {
            """
            val endpoint = Endpoint.get("read").errors(Status.NotFound, Status.Gone).returns(Status.NoContent)
            val call = endpoint.client(HttpClient(routes()))
            context(_: Raise<Status.NotFound>)
            suspend fun forwarded(): Status.NoContent = arrow.core.raise.recover({ call() }) { _: Status.Gone -> Status.NoContent }
            """
        }
        wrong("authentication and business errors cannot share a Raise type", "overlapping error types", "authentication error", "business error #1") {
            """val endpoint = Endpoint.secured(Security.bearer()).errors(case(Status.Unauthorized, text())).get("read").errors(case(Status.NotFound, text())).returns(Status.NoContent)"""
        }
        wrong("nonadjacent independent errors cannot share a Raise type", "business error #1", "business error #3") {
            """val endpoint = Endpoint.get("read").errors(case(Status.NotFound, text()), Status.Conflict, case(Status.Gone, text())).returns(Status.NoContent)"""
        }
        wrong("two nullable independent errors overlap at null", "overlapping error types") {
            """val endpoint = Endpoint.get("read").errors(case(Status.NotFound, json<Int?>()), case(Status.Gone, json<String?>())).returns(Status.NoContent)"""
        }
        wrong("generic factories are checked after their error types become equal", "overlapping error types") {
            """
            fun <A, B> contract(a: Output<A>, b: Output<B>) = Endpoint.get("read").errors(a, b).returns(Status.NoContent)
            val endpoint = contract(case(Status.NotFound, text()), case(Status.Gone, text()))
            """
        }
        wrong("bindings of supplied endpoints check overlapping errors", "overlapping error types") {
            """
            fun bind(endpoint: Endpoint2<InputAbsent, Unit, String, String, Status.NoContent>, http: HttpClient) = endpoint.client(http)
            """
        }
        wrong("bindings of supplied given endpoints check overlapping errors", "overlapping error types") {
            """
            fun bind(endpoint: GivenValue<Int, InputAbsent, Unit, Status.NoContent, Endpoint2<InputAbsent, Unit, String, String, Status.NoContent>>, http: HttpClient) = endpoint.client(http) { 1 }
            """
        }
        wrong("a given builder endpoint stream still needs a block", "streaming(http)") {
            """
            val endpoint = Endpoint.get("stream").errors(Status.NotFound).returns(ok(json.lines<Int>())).given(Header.int("Version"))
            val call = endpoint.client(HttpClient(routes())) { 1 }
            """
        }
        wrong("bindings of supplied scoped clients check overlapping errors", "overlapping error types") {
            """
            context(_: Raise<String>)
            suspend fun bind(client: EndpointStream2<InputAbsent, Unit, String, String, Status.NoContent>) = client.call { it }
            """
        }
        wrong("a tenth business error asks for a higher-arity issue", "declares 10 independent business errors", "support up to 9, plus authentication", "Open an issue for higher arity support") {
            """
            val nine = errors(Status.BadRequest, Status.NotFound, Status.Conflict, Status.Gone, Status.PreconditionFailed,
                Status.TooManyRequests, Status.InternalServerError, Status.ServiceUnavailable, Status.GatewayTimeout)
            val ten = nine.errors(Status.BadGateway)
            val unfinished = Endpoint.get("too-many").errors(ten)
            val endpoint = unfinished.returns(Status.NoContent)
            """
        }
        wrong("a secured tenth business error has the same limit", "declares 10 independent business errors", "Open an issue for higher arity support") {
            """
            val endpoint = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized).get("too-many")
                .errors(Status.BadRequest, Status.NotFound, Status.Conflict, Status.Gone, Status.PreconditionFailed,
                    Status.TooManyRequests, Status.InternalServerError, Status.ServiceUnavailable, Status.GatewayTimeout)
                .errors(Status.BadGateway).returns(Status.NoContent)
            """
        }
        right("nine business errors plus authentication and mixed comma arguments compile") {
            """
            val endpoint = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized).get("nine")
                .errors(Status.BadRequest, case(Status.NotFound, json<Int>()), Status.Conflict, Status.Gone, Status.PreconditionFailed,
                    Status.TooManyRequests, Status.InternalServerError, Status.ServiceUnavailable, Status.GatewayTimeout)
                .returns(Status.NoContent)
            val call: suspend context(Raise<Status.Unauthorized>, Raise<Status.BadRequest>, Raise<Int>, Raise<Status.Conflict>,
                Raise<Status.Gone>, Raise<Status.PreconditionFailed>, Raise<Status.TooManyRequests>, Raise<Status.InternalServerError>,
                Raise<Status.ServiceUnavailable>, Raise<Status.GatewayTimeout>) () -> Status.NoContent = endpoint.client(HttpClient(routes()))
            """
        }
        right("larger reusable descriptions and unrelated returns extensions remain valid") {
            """
            val nine = errors(Status.BadRequest, Status.NotFound, Status.Conflict, Status.Gone, Status.PreconditionFailed,
                Status.TooManyRequests, Status.InternalServerError, Status.ServiceUnavailable, Status.GatewayTimeout)
            val unfinished = Endpoint.get("unfinished").errors(nine.errors(Status.BadGateway))
            fun <D : ErrorDescription> EndpointBuilder<PublicAccess, InputAbsent, Unit, D>.returns(text: String): String = text
            val text = unfinished.returns("custom")
            """
        }

        // ───────────── responses: `Cases.TheType(…)` ─────────────

        right("exact statuses and fixed domain values keep their types") {
            """
            @OptIn(CustomStatusCode::class)
            object Custom : Status(299)
            object Missing
            val custom: StatusCase<Custom> = case(Custom).description("Custom success")
            val missing: Case<Missing> = case(Status.NotFound, fixed(Missing))
            val unit: Case<Unit> = case(Status.NoContent, fixed(Unit))
            val endpoint = Endpoint(GET, "custom", custom, case(Status.NotFound))
            val route = endpoint.server { if (false) raise(Status.NotFound); Custom }
            val client: suspend Raise<Status.NotFound>.() -> Custom = endpoint.client(HttpClient(routes(route)))
            """
        }
        wrong("a typed success refuses Unit", "Status.NoContent") {
            """val x = Endpoint(GET, "health", case(Status.NoContent)).server { Unit }"""
        }
        wrong("a typed success refuses another status", "expected 'Status.NoContent', actual 'Status.Accepted'") {
            """val x = Endpoint(GET, "health", case(Status.NoContent).description("Healthy")).server { Status.Accepted }"""
        }
        wrong("a typed error refuses another status", "Status.Unauthorized", "Status.NotFound") {
            """val x = Endpoint(GET, "item", case(Status.NoContent), case(Status.NotFound)).server { raise(Status.Unauthorized) }"""
        }
        wrong("forwarding a different status needs an explicit translation", "no context argument") {
            """
            val upstream = Endpoint(GET, "upstream", case(Status.NoContent), case(Status.Unauthorized))
            val call = upstream.client(HttpClient(routes()))
            val downstream = Endpoint(GET, "downstream", case(Status.NoContent), case(Status.NotFound))
            val route = downstream.server { call() }
            """
        }
        right("forwarding the same status and explicitly translating another status") {
            """
            val upstream = Endpoint(GET, "upstream", case(Status.NoContent), case(Status.Unauthorized))
            val call = upstream.client(HttpClient(routes()))
            val same = Endpoint(GET, "same", case(Status.NoContent), case(Status.Unauthorized)).server { call() }
            val mapped = Endpoint(GET, "mapped", case(Status.NoContent), case(Status.NotFound)).server {
                arrow.core.raise.recover({ call() }) { _: Status.Unauthorized -> raise(Status.NotFound) }
            }
            """
        }
        wrong("a generated object branch refuses a status codec carrying a header", "StatusCase<*>") {
            """
            val header = case(Status.Unauthorized, Header.string("Reason")).transform({ Status.Unauthorized }, { _: Status.Unauthorized -> "denied" })
            val x = Cases.ApiError(notFound = case(Status.NotFound, json()), invalid = case(Status.UnprocessableContent, json()), unauthorized = header, forbidden = case(Status.Forbidden))
            """
        }
        wrong("a named status value still cannot carry a body", "a response of Status.NoContent has no body") {
            """val status = Status.NoContent; val x = case(status, json<Int>())"""
        }
        right("a user factory argument is not mistaken for its returned status code") {
            """fun custom(ignored: Int): Status = Status(299); val x = case(custom(204), json<Int>())"""
        }
        wrong("noContent is removed", "unresolved reference 'noContent'") {
            """val x = noContent()"""
        }

        right("a header in a response") {
            """val x = case(Status.Created, Parts.Saved.Created(user = json(), location = Header.string("Location")))"""
        }
        wrong("a status that is a number", "A status is a Status: `Status.NotFound`, or `Status(299)` for one without a name.") {
            """val x = case(404, json<String>())"""
        }
        right("a status without a name") {
            """val x = case(Status(299), json<String>())"""
        }
        wrong("a query parameter in a response", "A response cannot carry a query parameter or a capture of the path. Use a header or a body.") {
            """val x = case(Status.Created, Parts.Saved.Created(user = json(), location = Query.string("location")))"""
        }
        wrong("a capture in a response", "actual type is 'Capture<Int>', but 'Part<") {
            """val x = ok(Path.int("id"))"""
        }
        wrong("a case is left out", "no value passed for parameter 'unauthorized'") {
            """val x = Cases.ApiError(notFound = case(Status.NotFound, json()), invalid = case(Status.UnprocessableContent, json()))"""
        }
        wrong("the case of another subclass", "actual type is 'Case<Saved.Created>', but 'Case<Saved.Updated>' was expected") {
            """
            val created = Parts.Saved.Created(user = json(), location = Header.string("Location"))
            val x = Cases.Saved(updated = case(Status.Ok, created), created = case(Status.Created, created))
            """
        }
        wrong("a body for an object", "actual type is 'Case<String>', but 'StatusCase<*>' was expected") {
            """val x = Cases.ApiError(notFound = case(Status.NotFound, json()), invalid = case(Status.UnprocessableContent, json()), unauthorized = case(Status.Unauthorized, json<String>()), forbidden = case(Status.Forbidden))"""
        }

        // ───────────── endpoints ─────────────

        // A wrong call fits no function, and the compiler lists the ones there are, each with what does not fit.
        wrong("a body where a response is expected", "none of the following candidates is applicable") {
            """val x = Endpoint(GET, "users", json<List<User>>())"""
        }
        wrong("the input as an argument, before the response", "none of the following candidates is applicable") {
            """val x = Endpoint(POST, "users", json<NewUser>(), created(json<User>()), apiError)"""
        }
        wrong("the input as an argument, after the response", "none of the following candidates is applicable") {
            """val x = Endpoint(POST, "users", created(json<User>()), json<NewUser>())"""
        }
        wrong("the input as an argument, after the errors", "none of the following candidates is applicable") {
            """val x = Endpoint(PUT, UserApi.user, ok(json<User>()), apiError, json<NewUser>())"""
        }
        wrong("a block and no response", "none of the following candidates is applicable") {
            """val x = Endpoint(POST, "users") { json<NewUser>() }"""
        }
        wrong("a block that takes a capture and no response", "none of the following candidates is applicable") {
            """val x = Endpoint(PUT, "users" / Path.int("id")) { id -> Parts.Pair(id, json<NewUser>()) }"""
        }

        // ───────────── the types of the standard library ─────────────

        right("a function for each of them, in the query, the headers and the path") {
            """
            enum class Sort { Name, Age }
            val x = Endpoint(GET, "events" / Path.uuid("id"), ok(json<String>())) { id ->
                Parts.Triple(id, Query.enum<Sort>("sort").default(Sort.Name), Header.instant("If-Modified-Since").optional())
            }
            val y: suspend (Triple<kotlin.uuid.Uuid, Sort, kotlin.time.Instant?>) -> String = x.client(HttpClient(routes()))
            val z: Part<Set<Int>, InRequest> = Query.int("id").set()
            """
        }
        wrong("a list of an optional parameter", "unresolved reference 'list'") {
            """val x = Query.int("id").optional().list()"""
        }

        // ───────────── a request that cannot be read ─────────────

        right("the errors say which of them it is") {
            """val x: Output<ApiError> = Cases.ApiError(notFound = case(Status.NotFound, json()), invalid = case(Status.UnprocessableContent, json()), unauthorized = case(Status.Unauthorized), forbidden = case(Status.Forbidden)).malformed { Invalid(it.map { problem -> problem.message }) }"""
        }
        wrong("an answer that is not one of the errors", "return type mismatch") {
            """val x: Output<ApiError> = apiError.malformed { problems -> problems.size }"""
        }
        wrong("the answer said where the endpoint is served", "no parameter with name 'malformed' found") {
            """val x = UserApi.get.server(malformed = { Invalid(emptyList()) }) { id -> User(id, "x") }"""
        }

        // ───────────── the checker: the block of an endpoint, as it is written ─────────────

        wrong(
            "a block that leaves a capture out",
            "the capture 'name' is not used. The input of an endpoint has every capture of its path.",
        ) {
            """
            val x = Endpoint(
                GET, "repos" / Path.string("owner") / Path.string("name") / "tags",
                ok(json<List<String>>()),
            ) { owner, name ->
                Parts.Pair(owner, Query.int("page"))
            }
            """
        }
        wrong("the only capture left out", "the capture 'id' is not used. The input of an endpoint has every capture of its path.") {
            """val x = Endpoint(PUT, "users" / Path.int("id"), ok(json<User>())) { json<NewUser>() }"""
        }
        wrong("a block that uses a capture twice", "the capture 'id' is used more than once. A capture fills one place of the input.") {
            """val x = Endpoint(GET, "users" / Path.int("id"), ok(json<User>())) { id -> Parts.Pair(id, id) }"""
        }
        right("a capture used once in each branch") {
            """
            val c = true
            val x = Endpoint(GET, "users" / Path.int("id"), ok(json<User>())) { id -> if (c) Parts.Pair(id, json<NewUser>()) else Parts.Pair(id, json<NewUser>()) }
            val y = Endpoint(GET, "users" / Path.int("id"), ok(json<User>())) { id ->
                when { c -> Parts.Pair(id, json<NewUser>()); else -> Parts.Pair(id, json<NewUser>()) }
            }
            """
        }
        wrong("a capture used twice in one branch", "the capture 'id' is used more than once. A capture fills one place of the input.") {
            """
            val c = true
            val x = Endpoint(GET, "users" / Path.int("id"), ok(json<User>())) { id -> if (c) Parts.Pair(id, id) else Parts.Pair(id, json<NewUser>()) }
            """
        }
        wrong("a capture used before a branch and in it", "the capture 'id' is used more than once. A capture fills one place of the input.") {
            """
            val c = true
            val x = Endpoint(GET, "users" / Path.int("id"), ok(json<User>())) { id -> Parts.Pair(id, if (c) id else Query.int("id")) }
            """
        }
        wrong(
            "captures named by constants",
            "this parameter is named 'name', but it takes the capture 'owner'. A block takes the captures in the order of the path.",
            "this parameter is named 'owner', but it takes the capture 'name'. A block takes the captures in the order of the path.",
        ) {
            """
            const val OWNER = "owner"
            const val NAME = "name"
            val x = Endpoint(GET, "repos" / Path.string(OWNER) / Path.string(NAME), ok(json<List<String>>())) { name, owner ->
                Parts.Branches(owner = owner, name = name, prefix = Query.string("prefix").default(""))
            }
            """
        }
        wrong(
            "a long path is read to its end",
            "this parameter is named 'name', but it takes the capture 'owner'. A block takes the captures in the order of the path.",
        ) {
            """
            val x = Endpoint(
                GET, "repos" / Path.string("owner") / "a" / "b" / "c" / "d" / "e" / "f" / "g" / "h" / "i" / "j" / "k" / "l" / "m" / "n" /
                    "o" / "p" / "q" / Path.string("name"),
                ok(json<List<String>>()),
            ) { name, owner -> Parts.Pair(name, owner) }
            """
        }
        wrong(
            "a block whose parameters have each other's name",
            "this parameter is named 'name', but it takes the capture 'owner'. A block takes the captures in the order of the path.",
            "this parameter is named 'owner', but it takes the capture 'name'. A block takes the captures in the order of the path.",
        ) {
            """
            val x = Endpoint(
                GET, "repos" / Path.string("owner") / Path.string("name") / "branches",
                ok(json<List<String>>()),
            ) { name, owner ->
                Parts.Branches(owner = owner, name = name, prefix = Query.string("prefix").default(""))
            }
            """
        }
        wrong(
            "a capture given to the property of another name",
            "the property 'owner' is filled from the capture 'name'. In a record, a capture has the name of its property.",
            "the property 'name' is filled from the capture 'owner'. In a record, a capture has the name of its property.",
        ) {
            """
            val x = Endpoint(
                GET, "repos" / Path.string("owner") / Path.string("name") / "branches",
                ok(json<List<String>>()),
            ) { a, b ->
                Parts.Branches(owner = b, name = a, prefix = Query.string("prefix").default(""))
            }
            """
        }
        wrong(
            "a path that is a value is read as well",
            "this parameter is named 'name', but it takes the capture 'owner'. A block takes the captures in the order of the path.",
        ) {
            """
            val repository = "repos" / Path.string("owner") / Path.string("name")
            val x = Endpoint(GET, repository / "tags", ok(json<List<String>>())) { name, owner -> Parts.Pair(name, owner) }
            """
        }
        wrong(
            "validation keeps the capture names of a path",
            "this parameter is named 'name', but it takes the capture 'owner'",
            "this parameter is named 'owner', but it takes the capture 'name'",
        ) {
            """
            val owner = Path.string("owner").length(1).pattern("[a-z]").validate("nonblank") { it.isNotBlank() }
            val repository = "repos" / owner / Path.string("name")
            val x = Endpoint(GET, repository, case(Status.NoContent)) { name, owner -> Parts.Pair(owner, name) }
            """
        }
        wrong(
            "numeric bounds keep the capture names of a path",
            "this parameter is named 'end', but it takes the capture 'start'",
        ) {
            """
            val path = "dates" / Path.int("start").min(1).max(31) / Path.int("end").range(1..31)
            val x = Endpoint(GET, path, case(Status.NoContent)) { end, start -> Parts.Pair(start, end) }
            """
        }
        right("parameters of other names, in the order of the path") {
            """
            val x = Endpoint(
                GET, "repos" / Path.string("owner") / Path.string("name") / "branches",
                ok(json<List<String>>()),
            ) { a, b ->
                Parts.Branches(owner = a, name = b, prefix = Query.string("prefix").default(""))
            }
            val y = Endpoint(PUT, "users" / Path.int("id"), ok(json<User>())) { Parts.Pair(it, json<NewUser>()) }
            """
        }
        right("a path of another module: its names cannot be read, its uses are counted") {
            """val x = Endpoint(PUT, UserApi.user, ok(json<User>())) { id -> Parts.Pair(id, json<NewUser>()) }"""
        }
        wrong("a path of another module with its capture left out", "the capture '_' is not used.") {
            """val x = Endpoint(PUT, UserApi.user, ok(json<User>())) { _ -> json<NewUser>() }"""
        }

        // ───────────── the checker: a response without a body ─────────────

        // 1xx, 204, 205 and 304 have no body (RFC 9110, 6.4.1). The library refuses one when the case is made, and the checker when it is written.
        wrong("a body in a 204", "a response of Status.NoContent has no body (RFC 9110, 6.4.1)") {
            """val x = case(Status.NoContent, json<User>())"""
        }
        wrong("an optional body in a 304 written as a number", "a response of Status(304) has no body") {
            """val x = case(Status(304), text().optional())"""
        }
        wrong("a body next to a header", "a response of Status.NotModified has no body") {
            """val x = case(Status.NotModified, Parts.Pair(Header.string("ETag"), json<User>()))"""
        }
        wrong("a stream in a val of its own", "a response of Status.ResetContent has no body") {
            """
            val events = json.events<User>()
            val x = case(Status.ResetContent, events)
            """
        }
        right("headers alone in a 304, and a body in a 200") {
            """
            val x = case(Status.NotModified, Header.string("ETag"))
            val y = case(Status.Ok, json<User>())
            val z = case(Status(299), json<User>())
            """
        }

        // ───────────── `transform`: a type of its own for a part ─────────────

        right("a transformed part keeps its kind") {
            """
            val owner: Capture<Owner> = Path.string("owner").transform(::Owner, Owner::value)
            val q: Part<Owner?, InRequest> = Query.string("owner").transform(::Owner, Owner::value).optional()
            val h: Part<Owner, Anywhere> = Header.string("X-Owner").transform(::Owner, Owner::value).default(Owner("kotlin"))
            val b: Part<String?, Anywhere> = json<User>().transform({ it.name }, { User(0, it) }).optional()
            val x = Endpoint(
                GET, "repos" / owner / Path.string("name") / "tags",
                ok(json<List<String>>()),
            ) { owner, name ->
                Parts.Tags(owner = owner, name = name.transform(::Repository, Repository::value))
            }
            """
        }
        wrong(
            "captures of two types given to each other's property",
            "argument type mismatch: actual type is 'Part<Repository, InRequest>', but 'Part<Owner, ",
        ) {
            """
            val x = Endpoint(
                GET, "repos" / Path.string("owner").transform(::Owner, Owner::value) / Path.string("name").transform(::Repository, Repository::value) / "tags",
                ok(json<List<String>>()),
            ) { owner, name ->
                Parts.Tags(owner = name, name = owner)
            }
            """
        }
        wrong("map, as on a list", "A part reads and writes, so its type changes in both directions: transform(to, from).") {
            """val x = Query.string("owner").map { Owner(it) }"""
        }
        wrong("map on a capture", "A capture is read and written, so its type changes in both directions: transform(to, from).") {
            """val x = "repos" / Path.string("owner").map(::Owner)"""
        }
        wrong("map on a response", "A response is read and written, so its type changes in both directions: transform(to, from).") {
            """val x = ok(json<String>()).map(::Owner)"""
        }
        wrong("transform with one function", "no value passed for parameter 'from'") {
            """val x = Query.string("owner").transform(::Owner)"""
        }

        // ───────────── servers and clients ─────────────

        wrong("a handler that returns another type", "return type mismatch: expected 'User', actual 'String'") {
            """val x = UserApi.get.server { id -> "user ${'$'}id" }"""
        }
        wrong("a handler that raises where no error is declared", "actual type is 'ApiError.NotFound', but 'Nothing' was expected") {
            """val x = UserApi.list.server { page -> if (page.size > 100) raise(NotFound("page")) else emptyList() }"""
        }
        wrong("a handler that raises another error", "actual type is 'String', but 'ApiError' was expected") {
            """val x = UserApi.get.server { id -> raise("no user ${'$'}id") }"""
        }
        wrong("a client that forgets one of the successes", "'when' expression must be exhaustive. Add the 'is Created' branch or an 'else' branch.") {
            """
            suspend fun Raise<ApiError>.x(save: suspend Raise<ApiError>.(SaveUser) -> Saved, input: SaveUser): String =
                when (val result = save(input)) {
                    is Updated -> "updated ${'$'}{result.user}"
                }
            """
        }
        wrong("a client of a failing endpoint called without a Raise", "no context argument for 'raise: Raise<E>' found") {
            """suspend fun x(get: suspend Raise<ApiError>.(Int) -> User): User = get(1)"""
        }
        right("a client called where Raise is a receiver, and where it is a context") {
            """
            suspend fun x(get: suspend Raise<ApiError>.(Int) -> User) = arrow.core.raise.either {
                val user = get(1)
                user.name
            }

            context(_: Raise<ApiError>)
            suspend fun y(get: suspend Raise<ApiError>.(Int) -> User): String = get(1).name

            context(_: Raise<ApiError>)
            suspend fun z(): String = UserApi.get.client(HttpClient(routes()))(1).name
            """
        }

        // ───────────── the call, with the client in the context ─────────────

        right("an endpoint called as it is, where a client and a Raise are in the context") {
            """
            context(_: HttpClient, _: Raise<ApiError>)
            suspend fun rename(id: Int, name: String): User = UserApi.rename(id to NewUser(name))

            // An endpoint without errors needs no Raise, and a stream is read in a block.
            context(_: HttpClient)
            suspend fun everyone(): List<User> = UserApi.export { users -> users.toList() }

            // `either` finds the error type, and a caller with errors of its own says what becomes of the one of the endpoint.
            suspend fun name(http: HttpClient) = context(http) { either { UserApi.get(1).name } }
            suspend fun mine(http: HttpClient): arrow.core.Either<String, User> =
                context(http) { either { withError({ e: ApiError -> e.toString() }) { UserApi.get(1) } } }

            // A secured endpoint is called as the others: its credential is the one that the client was given.
            suspend fun remove(http: HttpClient, token: suspend () -> String) =
                context(http.with(bearer, token)) { either { UserApi.delete(1) } }
            """
        }
        wrong("an endpoint called without a client in the context", "no context argument for 'http: HttpClient' found") {
            """context(_: Raise<ApiError>) suspend fun x(): User = UserApi.get(1)"""
        }
        wrong("a failing endpoint called without a Raise in the context", "no context argument for 'raise: Raise<E>' found") {
            """context(_: HttpClient) suspend fun x(): User = UserApi.get(1)"""
        }
        wrong("a failing endpoint called where another error is raised", "no context argument for 'raise: Raise<E>' found") {
            """context(_: HttpClient, _: Raise<String>) suspend fun x(): User = UserApi.get(1)"""
        }
        // One client is in a context: a program that calls two APIs says which one it means, `context(github) { … }`.
        wrong("an endpoint called with two clients in the context", "multiple potential context arguments for 'http: HttpClient' in scope") {
            """context(github: HttpClient, issuer: HttpClient) suspend fun x(): String = health()"""
        }
        // Said by the checker: for the compiler this is a call like any other, that returns a `Flow`.
        wrong(
            "a stream called without the block that reads it",
            "this response has a stream, and a stream is read in a block, before the call is over: `endpoint(input) { response -> … }`.",
        ) {
            """context(_: HttpClient) suspend fun x(): List<User> = UserApi.export().toList()"""
        }
        wrong("a response with a stream inside called without a block", "this response has a stream, and a stream is read in a block") {
            """
            val download = Endpoint(GET, "files" / Path.string("name"), ok(Parts.Pair(Header.string("X-Name"), stream()))) { name -> name }

            context(_: HttpClient)
            suspend fun x(): String = download("cat.png").first
            """
        }
        // The type of such a response is a pair, so the compiler takes the client that is a function. The checker says which one it is.
        wrong(
            "the client of a response with a stream inside, made as a function",
            "a part of this response is a stream, and a stream is read in a block. Its client is `streaming(http)`, and not `client(http)`.",
        ) {
            """
            val download = Endpoint(GET, "files" / Path.string("name"), ok(Parts.Pair(Header.string("X-Name"), stream()))) { name -> name }
            val x = download.client(HttpClient(routes()))
            """
        }
        right("a response with a stream inside, read in a block, and a stream that is sent") {
            """
            val download = Endpoint(GET, "files" / Path.string("name"), ok(Parts.Pair(Header.string("X-Name"), stream()))) { name -> name }

            context(_: HttpClient)
            suspend fun x(): String = download("cat.png") { (name, bytes) -> name + bytes.count() }

            suspend fun y(http: HttpClient): String = download.streaming(http)("cat.png") { (name, _) -> name }

            // A stream in the input is sent by the caller, and nothing waits for a block.
            val avatar = UserApi.avatar.client(HttpClient(routes()))

            context(_: HttpClient, _: Raise<ApiError>)
            suspend fun z(): Long = UserApi.avatar(1 to flowOf(kotlinx.io.bytestring.ByteString(1, 2, 3)))
            """
        }

        // ───────────── security ─────────────

        right("a scheme, the endpoints that it secures, its authentication, and a client") {
            """
            val keys = Security.apiKey(Header.string("X-Api-Key"))
            val report = Endpoint(GET, "report", ok(json<Int>()), apiError).secured(keys)
            val known = Authentication(keys, unauthenticated = { Unauthorized }) { key -> key }
            val tokens = Authentication(oauth, granted = { emptySet() }, unauthenticated = { Unauthorized }) { token -> token }
            val served = routes(
                report.server(known) { key -> key.length },
                UserApi.delete.server(Authentication(bearer, unauthenticated = { Unauthorized }) { token -> token }) { _, id -> Status.NoContent },
                purge.server(tokens) { _, id -> id },
            )
            val call: suspend Raise<ApiError>.() -> Int = report.client(HttpClient(served)) { "k1" }
            val all: List<Operation> = listOf(report, purge, UserApi.get)
            """
        }
        right("a security with a part, one whose credential may be missing, and one with names") {
            """
            class Call(val token: String, val tenant: String)

            val xero = oauth.with(Header.string("Xero-Tenant-Id"))
            val invoices = Endpoint(GET, "invoices", ok(json<Int>()), apiError).secured(xero, "invoices:read")
            val organisations = Authentication(xero, granted = { setOf("invoices:read") }, unauthenticated = { Unauthorized }, insufficient = { Forbidden }) { call ->
                call.first + call.second
            }
            val served = routes(invoices.server(organisations) { organisation -> organisation.length })
            val call: suspend Raise<ApiError>.() -> Int = invoices.client(HttpClient(served)) { "token" to "acme" }

            val home = Endpoint(GET, "home", ok(json<Int>()), apiError).secured(xero.optional())
            val visitors = Authentication(xero.optional(), granted = { it?.let { emptySet() } }) { call -> if (call?.second == "nobody") raise(Forbidden) else call?.first }
            val x = home.server(visitors) { token -> token?.length ?: 0 }
            val y: suspend Raise<ApiError>.() -> Int = home.client(HttpClient(served)) { null }

            val named = xero.transform({ Call(it.first, it.second) }, { it.token to it.tenant })
            val z = Authentication(named, granted = { emptySet() }, unauthenticated = { Unauthorized }) { call -> call.tenant }
            val key = Security.apiKey(Header.string("X-Api-Key")).optional()
            """
        }
        wrong("a secured endpoint served without authentication", "no value passed for parameter 'authentication'") {
            """val x = UserApi.delete.server { _: Admin, id: Int -> }"""
        }
        wrong("a secured endpoint called without a credential", "no value passed for parameter 'credential'") {
            """val x = UserApi.delete.client(HttpClient(routes()))"""
        }
        wrong("an authentication of a scheme with another credential", "actual type is 'Authentication<BasicCredentials, BasicCredentials, ApiError.Unauthorized>', but 'Authentication<String,") {
            """val x = UserApi.delete.server(Authentication(Security.basic(), unauthenticated = { Unauthorized }) { it }) { _, id -> }"""
        }
        wrong("a secured endpoint without an error for a caller that is not let in", "return type mismatch: expected 'Nothing', actual 'ApiError.Unauthorized'") {
            """
            val open = Endpoint(GET, "open", ok(json<String>())).secured(bearer)
            val x = open.server(Authentication(bearer, unauthenticated = { Unauthorized }) { it }) { who -> who }
            """
        }
        // Left to the plain 401, a request without a credential needs no error of the API: an endpoint without errors is secured as well.
        right("a secured endpoint without errors, and an authentication that says no error for a request without a credential") {
            """
            val open = Endpoint(GET, "open", ok(json<String>())).secured(bearer)
            val x = open.server(Authentication(bearer) { it }) { who -> who }
            val sessions = Authentication(bearer) { token -> if (token.isEmpty()) raise(Forbidden) else token }
            val y = UserApi.delete.server(sessions) { _, id -> Status.NoContent }
            val z = Authentication(oauth, granted = { emptySet() }) { token -> if (token.isEmpty()) raise(Forbidden) else token }
            """
        }
        wrong("scopes for a scheme that has none", "actual type is 'Security<String, Security.Required>', but 'Security<", "Security.Scoped>' was expected") {
            """val x = Endpoint(GET, "report", ok(json<Int>()), apiError).secured(bearer, "report:read")"""
        }
        // An authentication that does not say the scopes of its principal would let in a token without them (issue 7).
        wrong("an authentication of OAuth 2 that does not say the scopes of a principal", "none of the following candidates is applicable") {
            """val x = Authentication(oauth) { token -> token }"""
        }
        wrong("an authentication of an optional OAuth 2 that does not say the scopes of a principal", "none of the following candidates is applicable") {
            """val x = Authentication(oauth.optional()) { token -> token }"""
        }
        right("an authentication of OAuth 2 whose principals have no scopes, and says so") {
            """val x = Authentication(oauth, granted = { emptySet() }, unauthenticated = { Unauthorized }) { token -> token }"""
        }
        wrong("the scopes of a principal for a scheme that has none", "actual type is 'Security<String, Security.Required>', but 'Security<", "Security.RequiredScoped>' was expected") {
            """val x = Authentication(bearer, granted = { emptySet() }, unauthenticated = { Unauthorized }) { token -> token }"""
        }
        wrong("an API key that can be absent, said of its parameter and not of the security", "actual type is 'Part<String?, Anywhere>', but 'Parameter<") {
            """val x = Security.apiKey(Header.string("X-Api-Key").optional())"""
        }

        // A credential that must be there, and one that may be there.

        // The compiler has four functions to choose from here, and says so. It does not say what is wrong with the argument.
        wrong("the answer for a request that has no credential as a value", "actual type is 'ApiError.Unauthorized', but '(Raise<") {
            """val x = Authentication(bearer, unauthenticated = Unauthorized) { token -> token.length }"""
        }
        wrong("an answer for a request that has no credential, where nobody is refused for that", "actual type is 'Security<String?, Security.Optional>', but 'Security<", "Security.Required>' was expected") {
            """val x = Authentication(bearer.optional(), unauthenticated = { Unauthorized }) { token -> token }"""
        }
        // An authentication that refuses nobody raises nothing, so its error type is said: as for `either { 1 }`.
        wrong("an authentication that lets everyone in, and does not say that it has no error", "cannot infer type for type parameter 'E'") {
            """val anyone = Authentication(bearer.optional()) { token -> token }"""
        }
        wrong("an authentication that lets every credential in, and does not say that it has no error", "cannot infer type for type parameter 'E'") {
            """val x = Authentication(bearer) { token -> token.length }"""
        }
        right("an authentication that lets everyone in, known or not") {
            """
            val home = Endpoint(GET, "home", ok(json<User>()), apiError).secured(bearer.optional())
            val anyone = Authentication<_, _, Nothing>(bearer.optional()) { token -> token }
            val x = home.server(anyone) { token -> User(0, token ?: "nobody") }
            """
        }
        wrong("a credential that may be missing and is not checked for null", "unsafe call on receiver of nullable type 'String?'") {
            """val x = Authentication<_, _, Nothing>(bearer.optional()) { token -> token.length }"""
        }
        wrong("null for a credential that must be there", "null cannot be a value of a non-null type 'String'") {
            """val x = UserApi.me.client(HttpClient(routes())) { null }"""
        }
        wrong("an authentication of a credential that may be missing, for an endpoint where it must be there", "actual type is 'Authentication<String?, String?, Nothing>', but 'Authentication<String,") {
            """
            val anyone = Authentication<_, _, Nothing>(bearer.optional()) { it }
            val x = UserApi.delete.server(anyone) { _, id -> }
            """
        }
        wrong("a credential that may be missing twice", "none of the following candidates is applicable") {
            """val x = bearer.optional().optional()"""
        }

        // A security, and a part that is none: `secured` and `given`.

        right("an endpoint that is given a part, its server and its client") {
            """
            val versioned = UserApi.get.given(Header.int("Api-Version"))
            val served = routes(versioned.server { version, id -> if (version > 2) raise(NotFound("version")) else User(id, "Ada") })
            val call: suspend Raise<ApiError>.(Int) -> User = versioned.client(HttpClient(served)) { 2 }
            """
        }
        wrong("an endpoint that is given a part, called without it", "no value passed for parameter 'given'") {
            """val x = UserApi.get.given(Header.int("Api-Version")).client(HttpClient(routes()))"""
        }
        wrong("a part as a security", "actual type is 'Parameter<String, Anywhere>', but 'Security<") {
            """val x = UserApi.get.secured(Header.string("X-Tenant"))"""
        }
        wrong("a security as a part that an endpoint is given", "actual type is 'Security<String, Security.Required>', but 'Part<") {
            """val x = UserApi.get.given(bearer)"""
        }
        wrong("a security as a part of a security", "actual type is 'Security<String, Security.Required>', but 'Part<") {
            """val x = bearer.with(Security.apiKey(Header.string("X-Api-Key")))"""
        }

        // ───────────── tokens: `http-jwt` ─────────────

        right("a verifier of the tokens of an issuer, and the authentication that asks it") {
            """
            val access = Jwt.verifier<Access>(Jwks(HttpClient(routes())), issuers = setOf(ISSUER), audiences = setOf(AUDIENCE), type = "at+jwt")
            val tokens = Authentication(oauth, granted = { it.scopes }, unauthenticated = { Unauthorized }) { token ->
                withError({ _: JwtProblem -> Unauthorized }) { access.verify(token) }
            }
            val x = purge.server(tokens) { _, id -> id }
            val own = Jwt.verifier<Access>(Key.secret(Algorithm.HS256, ByteArray(32)))
            val stored = Jwt.verifier<Access>(Jwks { "{}" })
            suspend fun read(token: String) = either { own.verify(token) }
            """
        }
        wrong("a token read where its problem has nowhere to go", "no context argument for 'raise: Raise<JwtProblem>' found") {
            """suspend fun who(access: JwtVerifier<Access>, token: String): String = access.verify(token).sub"""
        }
        // The compiler asks for the place where a `JwtProblem` becomes an error of the API: `withError`.
        wrong("a problem of a token that is not turned into an error of the API", "no context argument for 'raise: Raise<JwtProblem>' found") {
            """
            val access = Jwt.verifier<Access>(Jwks(HttpClient(routes())))
            val x = purge.server(Authentication(oauth, granted = { it.scopes }, unauthenticated = { Unauthorized }) { token -> access.verify(token) }) { _, id -> id }
            """
        }
        wrong("the same, with the authentication as a value of its own", "actual type is 'Authentication<String, Access, Any>', but 'Authentication<String,") {
            """
            val access = Jwt.verifier<Access>(Jwks(HttpClient(routes())))
            val tokens = Authentication(oauth, granted = { it.scopes }, unauthenticated = { Unauthorized }) { token -> access.verify(token) }
            val x = purge.server(tokens) { _, id -> id }
            """
        }
        wrong("a secret as a text", "actual type is 'String', but 'ByteArray' was expected") {
            """val x = Key.secret(Algorithm.HS256, "secret")"""
        }
        // The keys are asked for with an HTTP client, and a client is for a host: `Jwks(client, "path")`.
        wrong("the keys of an issuer as an address", "actual type is 'String', but 'HttpClient' was expected") {
            """val x = Jwks("https://id.example.com/.well-known/jwks.json")"""
        }
        wrong("an algorithm that a token may not have", "unresolved reference 'none'") {
            """val x = Key.jwk("{}", rsa = Algorithm.none)"""
        }
        wrong("a source of keys of one's own", "anonymous object cannot extend a sealed class") {
            """val x = object : KeySource() {}"""
        }
        right("scoped decoding recovers a stream while forwarding authentication and the other error") {
            """
            val endpoint = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized).get("scoped")
                .errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<Int>())).returns(Status.NoContent)
            context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>)
            suspend fun run(http: HttpClient): Int = endpoint.exchange(http) { response ->
                arrow.core.raise.recover({ response.decode(); 0 }) { problems: Flow<Int> -> problems.toList().size }
            }
            """
        }
        wrong("scoped decoding still requires the stream error context", "no context argument") {
            """
            val endpoint = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized).get("scoped")
                .errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<Int>())).returns(Status.NoContent)
            context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>)
            suspend fun run(http: HttpClient) = endpoint.exchange(http) { response -> response.decode() }
            """
        }
        wrong("scoped decoding still requires authentication even when business errors are handled", "no context argument") {
            """
            val endpoint = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized).get("scoped")
                .errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<Int>())).returns(Status.NoContent)
            context(_: Raise<Status.NotFound>, _: Raise<Flow<Int>>)
            suspend fun run(http: HttpClient) = endpoint.exchange(http) { response -> response.decode() }
            """
        }
        right("an exchange can leave the response unread without requiring Raise contexts") {
            """
            val endpoint = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized).get("scoped")
                .errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<Int>())).returns(Status.NoContent)
            suspend fun run(http: HttpClient): Int = endpoint.exchange(http) { 0 }
            """
        }

        wrong("exchange checks overlapping errors on a supplied public endpoint", "overlapping error types", "business error #1", "business error #2") {
            """
            suspend fun bind(endpoint: Endpoint2<InputAbsent, Unit, String, String, Status.NoContent>, http: HttpClient) =
                endpoint.exchange(http) { 0 }
            """
        }
        wrong("exchange checks authentication against the business error on a supplied endpoint", "authentication error", "business error #1") {
            """
            suspend fun bind(endpoint: SecuredEndpoint1<String, InputAbsent, Unit, String, String, Status.NoContent>, http: HttpClient) =
                endpoint.exchange(http) { 0 }
            """
        }
        wrong("given exchange checks the wrapped endpoint error slots", "overlapping error types") {
            """
            suspend fun bind(endpoint: GivenValue<Int, InputAbsent, Unit, Status.NoContent, Endpoint2<InputAbsent, Unit, String, String, Status.NoContent>>, http: HttpClient) =
                endpoint.exchange(http, given = { 7 }) { 0 }
            """
        }
        wrong("member decode checks the error slots of a supplied response", "response error #1", "response error #2") {
            """
            context(_: Raise<String>)
            suspend fun read(response: ScopedResponse2<String, String, Status.NoContent>) = response.decode()
            """
        }
        wrong("member decode rejects subtype overlap", "overlapping error types") {
            """
            context(_: Raise<CharSequence>)
            suspend fun read(response: ScopedResponse2<CharSequence, String, Status.NoContent>) = response.decode()
            """
        }
        wrong("member decode rejects nullable error overlap", "overlapping error types") {
            """
            context(_: Raise<Int?>, _: Raise<String?>)
            suspend fun read(response: ScopedResponse2<Int?, String?, Status.NoContent>) = response.decode()
            """
        }
        wrong("generic response factories are checked after substitution", "response error #1", "response error #2") {
            """
            fun <A, B> forward(response: ScopedResponse2<A, B, Status.NoContent>) = response
            fun bind(response: ScopedResponse2<String, String, Status.NoContent>) = forward(response)
            """
        }
        wrong("decode checks all ten response slots", "response error #1", "response error #10") {
            """
            context(_: Raise<String>, _: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>, _: Raise<Status.Conflict>, _: Raise<Status.Gone>,
                _: Raise<Status.PreconditionFailed>, _: Raise<Status.TooManyRequests>, _: Raise<Status.InternalServerError>, _: Raise<Status.ServiceUnavailable>)
            suspend fun read(response: ScopedResponse10<String, Status.Unauthorized, Status.NotFound, Status.Conflict, Status.Gone,
                Status.PreconditionFailed, Status.TooManyRequests, Status.InternalServerError, Status.ServiceUnavailable, String, Status.NoContent>) = response.decode()
            """
        }
        right("decode leaves payload generics alone") {
            """
            class Envelope<A, B>
            context(_: Raise<Envelope<String, String>>, _: Raise<Status.NotFound>)
            suspend fun read(response: ScopedResponse2<Envelope<String, String>, Status.NotFound, Status.NoContent>) = response.decode()
            """
        }
        right("unrelated member decode is not an HTTP binding") {
            """
            class Local(val payload: ScopedResponse2<String, String, Status.NoContent>) { fun decode() = 0 }
            fun read(local: Local) = local.decode()
            """
        }
        right("given exchange recovers its streamed error within the callback") {
            """
            val endpoint = Endpoint.get { "scoped" / int("id") }.errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<Int>()))
                .returns(Status.NoContent).given(Header.int("Version"))
            context(_: Raise<Status.NotFound>)
            suspend fun read(http: HttpClient) = endpoint.exchange(http, 1, given = { 7 }) { response ->
                arrow.core.raise.recover({ response.decode(); 0 }) { problems: Flow<Int> -> problems.toList().size }
            }
            """
        }
        right("scoped decode may return a streamed success inside the callback") {
            """
            val endpoint = Endpoint.get("scoped").returns(ok(json.lines<Int>()))
            suspend fun read(http: HttpClient) = endpoint.exchange(http) { response -> response.decode().toList() }
            """
        }
        right("given exchange with no input has no Unit argument") {
            """
            val endpoint = Endpoint.get(Path("scoped")).returns(Status.NoContent).given(Header.int("Version"))
            suspend fun read(http: HttpClient) = endpoint.exchange(http, given = { 7 }) { response -> response.decode() }
            """
        }
        wrong("exchange with explicit Unit input still requires that argument", "no value passed for parameter 'input'") {
            """
            val endpoint = Endpoint.get("scoped").parameters { fixed(Unit) }.returns(Status.NoContent)
            suspend fun read(http: HttpClient) = endpoint.exchange(http, block = { response -> response.decode() })
            """
        }
        wrong("given exchange with explicit Unit input still requires that argument", "no value passed for parameter 'input'") {
            """
            val endpoint = Endpoint.get("scoped").parameters { fixed(Unit) }.returns(Status.NoContent).given(Header.int("Version"))
            suspend fun read(http: HttpClient) = endpoint.exchange(http, given = { 7 }, block = { response -> response.decode() })
            """
        }

        right("a scoped success payload is not another error slot") {
            """
            context(_: Raise<String>, _: Raise<Status.NotFound>)
            suspend fun read(response: ScopedResponse2<String, Status.NotFound, String>): String = response.decode()
            """
        }
        right("a given field with an error payload type is not another error slot") {
            """
            val endpoint = Endpoint.get("scoped").errors(case(Status.NotFound, text()), Status.Gone)
                .returns(Status.NoContent).given(Header.string("Tenant"))
            suspend fun read(http: HttpClient) = endpoint.exchange(http, given = { "Ada" }) { 0 }
            """
        }

        wrong("a generated public client exposes no protected operation", "unresolved reference 'account'") {
            """suspend fun read(client: example.bound.OfficePublicClient) = client.account()"""
        }
        wrong("a protected-only child group is absent from the public view", "unresolved reference 'holds'") {
            """fun read(client: example.bound.OfficePublicClient) = client.holds"""
        }
        wrong("a raw client cannot construct an authenticated generated view", "no value passed for parameter 'credential'") {
            """fun bind(http: HttpClient) = example.bound.OfficeClient(example.bound.Office, http)"""
        }
        wrong("credentials configured on a raw transport do not expose protected members", "unresolved reference 'account'") {
            """
            import example.bound.client
            suspend fun read(http: HttpClient) = example.bound.Office.client(http.with(example.bound.officeSecurity) { "Ada" }).account()
            """
        }
        wrong("a generated ordinary call requires its authentication context", "no context argument") {
            """suspend fun read(client: example.bound.OfficeClient) = client.account()"""
        }
        wrong("a generated ordinary call retains its second business context", "no context argument") {
            """
            context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>)
            suspend fun read(client: example.bound.OfficeClient) = client.holds.release(1)
            """
        }
        right("a generated scoped callback can leave the response unread") {
            """suspend fun read(client: example.bound.OfficeClient) = client.validate.exchange(1) { 7 }"""
        }
        right("a generated scoped callback recovers only the streamed error") {
            """
            context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>)
            suspend fun read(client: example.bound.OfficeClient) = client.validate.exchange(1) { response ->
                arrow.core.raise.recover({ response.decode(); 0 }) { problems: Flow<Int> -> problems.toList().size }
            }
            """
        }
        wrong("a generated decode still requires its streamed error context", "no context argument") {
            """
            context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>)
            suspend fun read(client: example.bound.OfficeClient) = client.validate.exchange(1) { it.decode() }
            """
        }
        wrong("a generated call with no input does not accept Unit", "actual type is 'Unit'") {
            """suspend fun read(client: example.bound.OfficePublicClient) = client.health(Unit)"""
        }
        wrong("a generated exchange with explicit Unit cannot omit the input", "no value passed for parameter 'input'") {
            """suspend fun read(client: example.bound.OfficePublicClient) = client.explicitUnit.exchange { it.decode() }"""
        }
        wrong("a generated given call with explicit Unit cannot omit the input", "no value passed for parameter 'input'") {
            """suspend fun read(client: example.bound.OfficePublicClient) = client.unitVersion(given = { 7 })"""
        }
        right("a generated no-input call and explicit Unit call keep their syntax") {
            """
            suspend fun read(client: example.bound.OfficePublicClient) {
                client.health()
                client.health.exchange { it.decode() }
                client.explicitUnit(Unit)
                client.explicitUnit.exchange(Unit) { it.decode() }
                client.unitVersion(Unit, given = { 7 })
            }
            """
        }
        wrong("a generated streamed success requires a callback", "no value passed for parameter 'block'") {
            """suspend fun read(client: example.bound.OfficePublicClient) = client.events()"""
        }
        right("a generated streamed success can be collected in either scoped form") {
            """
            suspend fun read(client: example.bound.OfficePublicClient) {
                client.events { it.toList() }
                client.events.exchange { it.decode().toList() }
            }
            """
        }

    }

    private val prelude = """
        import arrow.core.raise.Raise
        import arrow.core.raise.context.raise
        import arrow.core.raise.either
        import arrow.core.raise.withError
        import example.*
        import example.ApiError.*
        import example.Saved.*
        import http.*
        import http.Method.*
        import http.jwt.*
        import io.github.nomisrev.jwt.*
        import kotlinx.coroutines.flow.*
    """.trimIndent()

    /** One run of the compiler for all the snippets: each is a file in a package of its own. */
    private val errors: Map<Int, List<String>> by lazy {
        val directory = Files.createTempDirectory("misuse").toFile()
        val files = uses.mapIndexed { index, use ->
            File(directory, "use$index.kt").apply { writeText("package misuse.use$index\n\n$prelude\n\n${use.code.trimIndent()}\n") }
        }
        val output = ByteArrayOutputStream()
        val classpath = System.getProperty("java.class.path")
        val checker = classpath.split(File.pathSeparator).single { "http-checker" in File(it).name }
        val exit = K2JVMCompiler().exec(
            PrintStream(output),
            "-no-stdlib", "-no-reflect",
            "-Xplugin=$checker",
            // What every user of `http` turns on: the methods are members of a companion block, and a caller of one needs the feature.
            "-XXLanguage:+CompanionBlocks",
            "-classpath", classpath,
            "-jvm-target", System.getProperty("java.specification.version"),
            "-d", File(directory, "out").path,
            *files.map { it.path }.toTypedArray(),
        )
        val lines = output.toString().lines()
        assertEquals(ExitCode.COMPILATION_ERROR, exit, lines.joinToString("\n"))
        directory.deleteRecursively()
        val found = Regex("""use(\d+)\.kt:\d+:\d+: error: (.*)""")
        lines.mapNotNull { found.find(it) }.groupBy({ it.groupValues[1].toInt() }, { it.groupValues[2] })
    }

    @TestFactory
    fun `what the compiler says`(): List<DynamicTest> = uses.mapIndexed { index, use ->
        dynamicTest(use.name) {
            val said = errors[index].orEmpty()
            if (System.getenv("MISUSE_PRINT") != null) println("${use.name}\n" + said.joinToString("\n") { "    $it" })
            if (use.messages.isEmpty()) assertEquals([], said, "should compile")
            else {
                assertTrue(said.isNotEmpty(), "should not compile")
                for (message in use.messages) assertTrue(said.any { message in it }, "expected \"$message\" in:\n" + said.joinToString("\n"))
            }
        }
    }
}
