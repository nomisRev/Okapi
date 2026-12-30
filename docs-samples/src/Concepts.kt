package samples.concepts

import http.*
import http.Method.*
import http.jsonschema.Direction
import http.jsonschema.Draft
import http.jsonschema.jsonSchema
import http.openapi.ApiInfo
import http.openapi.documentation
import http.openapi.openApiJson
import kotlinx.serialization.Serializable
import samples.start.User

// The page docs/endpoint-as-a-value.md shows the regions of this file.

// --8<-- [start:path]
val user = "users" / Path.int("id")

val get = Endpoint(GET, user, ok(json<User>()))
val delete = Endpoint(DELETE, user, case(Status.NoContent))
// --8<-- [end:path]

// --8<-- [start:status-values]
val missing: StatusCase<Status.NotFound> = case(Status.NotFound)
    .description("Unknown user")

object Released
val released: Case<Released> = case(Status.NoContent, fixed(Released))

@OptIn(CustomStatusCode::class)
object CustomRefusal : Status(499)
val customRefusal: StatusCase<CustomRefusal> = case(CustomRefusal)
// --8<-- [end:status-values]

// --8<-- [start:input]
@Parts
data class Search(val text: String, val page: Int = 1)

val search = Endpoint(GET, "users", ok(json<List<User>>())) {
    Parts.Search(text = Query.string("q"), page = Query.int("page").default(1))
}
// --8<-- [end:input]

// --8<-- [start:capture]
@Serializable
data class NewName(val name: String)

@Parts
data class Rename(val id: Int, val name: NewName)

val rename = Endpoint(PATCH, user, ok(json<User>())) { id ->
    Parts.Rename(id = id, name = json())
}
// --8<-- [end:capture]

// --8<-- [start:encode]
val request: Request = search.encode(Search("ada", page = 2))
// --8<-- [end:encode]

// --8<-- [start:openapi]
val document: String = openApiJson(ApiInfo("Users", "1.0"), [get, delete, search, rename])
// --8<-- [end:openapi]

// --8<-- [start:examples]
val lookup = Endpoint(GET, user, ok(json<User>()), case(Status.NotFound, text()))
    .example(42, User(42, "Ada"), name = "found")
    .requestExample(17, name = "missing")
    .errorExample("Unknown user", name = "missing")
    .responseExample(User(7, "Grace"), name = "another")

val examples = openApiJson(ApiInfo("Users", "1.0"), [lookup])
// --8<-- [end:examples]

// --8<-- [start:form-examples]
val orderFields = Parts.Pair(Field.string("title"), Field.int("copies").list())
val order = Endpoint(POST, "order", case(Status.NoContent)) { form(orderFields) }
    .requestExample("Ada + tea" to [2, 7], name = "order")
val upload = Endpoint(POST, "upload", case(Status.NoContent)) { multipart(orderFields) }
    .requestExample("Ada + tea" to [2, 7])
// --8<-- [end:form-examples]

// --8<-- [start:stream-examples]
val users = exampleFlow([User(42, "Ada"), User(7, "Grace")])
val sync = Endpoint(POST, "teams" / Path.int("team").min(1) / "users", ok(json.events<User>())) { team ->
    Parts.Pair(team, json.lines<User>().items(min = 1) { it.name.isNotBlank() })
}.example(3 to users, users, name = "import")
// --8<-- [end:stream-examples]

// --8<-- [start:viewers]
val api = [get.server { id -> User(id, "Ada") }]
val docs = documentation("docs", ApiInfo("Users", "1.0"), api)
val application = routes(api + docs)
// --8<-- [end:viewers]

// --8<-- [start:schema]
val userInput = jsonSchema(User.serializer(), Direction.Decode)
val userOutput = jsonSchema(User.serializer(), Direction.Encode, draft = Draft.Draft07)
// --8<-- [end:schema]
