package example

import http.*
import http.Method.*
import kotlinx.serialization.Serializable
import kotlin.time.Instant
import kotlin.uuid.Uuid

// `@Serializable` is for bodies: `json` is the format of this API, and `json<User>()` is a body in it.
// `@Parts` and `@Cases` ask for the functions behind `Parts.` and `Cases.`.
@Serializable
data class User(val id: Int, val name: String)

@Serializable
data class NewUser(val name: String)

// ───────────────────────── Written once for the whole API ─────────────────────────

@Cases
sealed interface ApiError {
    @Serializable
    data class NotFound(val what: String) : ApiError

    @Serializable
    data class Invalid(val problems: List<String>) : ApiError

    data object Unauthorized : ApiError

    data object Forbidden : ApiError
}

// A request that cannot be read is one of these errors too: said here, it holds for every endpoint that has them.
val apiError = Cases.ApiError(
    notFound = case(Status.NotFound, json()),
    invalid = case(Status.UnprocessableContent, json()),
    unauthorized = case(Status.Unauthorized),
    forbidden = case(Status.Forbidden),
).malformed { problems -> ApiError.Invalid(problems.map { it.message }) }

@Parts
data class Page(val number: Int = 1, val size: Int = 20)

val paging = Parts.Page(
    number = Query.int("page").default(1),
    size = Query.int("size").default(20),
)

// A security scheme is a value too. The API says which one it has, and not how a server verifies it.
val bearer = Security.bearer()

val oauth = Security.oauth2(
    authorizationCode("https://id.example.com/authorize", "https://id.example.com/token"),
    clientCredentials("https://id.example.com/token"),
)

// ───────────────────────── More than one success ─────────────────────────

@Cases
sealed interface Saved {
    data class Updated(val user: User) : Saved

    data class Created(val user: User, val location: String) : Saved
}

val saved = Cases.Saved(
    updated = case(Status.Ok, Parts.Saved.Updated(user = json())),
    created = case(Status.Created, Parts.Saved.Created(user = json(), location = Header.string("Location"))),
)

// ───────────────────────── The endpoints ─────────────────────────

@Parts
data class SaveUser(val id: Int, val ifMatch: String? = null, val user: NewUser)

object UserApi {
    // A path is a value, so the endpoints of one resource share it. The capture is declared here, and nowhere else.
    val user = "users" / Path.int("id").description("User ID")

    val list = Endpoint(GET, "users", ok(json<List<User>>())) { paging }
        .documented(summary = "List users", tags = ["Users"], id = "listUsers")

    // One capture and nothing else: the capture is the input.
    val get = Endpoint(GET, user, ok(json<User>()), apiError)
        .documented(summary = "Find a user", tags = ["Users"])

    val create = Endpoint(POST, "users", created(json<User>()), apiError) { json<NewUser>() }

    // The path hands its capture to the block, and the block says which property it fills.
    val save = Endpoint(PUT, user, saved, apiError) { id ->
        Parts.SaveUser(id = id, ifMatch = Header.string("If-Match").optional(), user = json())
    }

    // Two things and no class for them: a pair is a class too, and the library has `Parts.Pair` for it.
    val rename = Endpoint(PATCH, user, ok(json<User>()), apiError) { id -> Parts.Pair(id, json<NewUser>()) }

    val delete = Endpoint(DELETE, user, case(Status.NoContent), apiError).secured(bearer)

    // No input: the server knows the user from the credential.
    val me = Endpoint(GET, "me", ok(json<User>()), apiError).secured(bearer)

    // A body that is not read whole is a flow, on the server and on the client: here each user on a line of its own.
    val export = Endpoint(GET, "users/export", ok(json.lines<User>()))

    // And bytes as they arrive are a flow of them: an upload of any size.
    val avatar = Endpoint(PUT, user / "avatar", ok(json<Long>()), apiError) { id -> Parts.Pair(id, stream(MediaType.Image.Png)) }
}

// Two captures, a record inside a record, and an endpoint without an input.

@Parts
data class Branches(val owner: String, val name: String, val prefix: String = "")

// Two captures of one type can be taken for each other, and then it is the checker that says so.
// With `transform` each has a type of its own, and the compiler tells them apart.
@JvmInline
value class Owner(val value: String)

@JvmInline
value class Repository(val value: String) {
    init {
        require(value.isNotBlank()) { "a repository has a name" }
    }
}

@Parts
data class Tags(val owner: Owner, val name: Repository)

object RepositoryApi {
    val branches = Endpoint(
        GET, "repos" / Path.string("owner") / Path.string("name") / "branches",
        ok(json<List<String>>()),
    ) { owner, name ->
        Parts.Branches(owner = owner, name = name, prefix = Query.string("prefix").default(""))
    }

    private val owner = Path.string("owner").transform(::Owner, Owner::value)
    private val repository = Path.string("name").transform(::Repository, Repository::value)

    val tags = Endpoint(GET, "repos" / owner / repository / "tags", ok(json<List<String>>())) { owner, name ->
        Parts.Tags(owner = owner, name = name)
    }

    // Two captures and nothing else: the input is the pair of them, in the order of the path, and there is no block.
    val stars = Endpoint(GET, "repos" / owner / repository / "stars", ok(json<Int>()))
}

// The types of the standard library: a function for each, in the query, the headers and the path.

enum class Level { Info, Warning, Error }

@Parts
data class Events(val id: Int, val since: Instant? = null, val levels: Set<Level> = [], val request: Uuid? = null)

// A path value under a prefix keeps its capture.
val events = Endpoint(GET, "audit" / UserApi.user / "events", ok(json<List<String>>())) { id ->
    Parts.Events(
        id = id,
        since = Query.instant("since").optional(),
        // `?level=Warning&level=Error`: a parameter that comes more than once.
        levels = Query.enum<Level>("level").set(),
        request = Header.uuid("X-Request-Id").optional(),
    )
}

@Parts
data class Search(val text: String, val page: Page)

val search = Endpoint(POST, "search", ok(json<List<User>>())) { Parts.Search(text = json(), page = paging) }

// A token of OAuth 2 can be asked for scopes.
val purge = Endpoint(DELETE, "audit" / UserApi.user / "events", ok(json<Int>()), apiError).secured(oauth, "audit:write")

val health = Endpoint(GET, "health", ok(text()))
