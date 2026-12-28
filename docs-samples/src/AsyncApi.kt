package samples.asyncapi

// --8<-- [start:contracts]
import http.*
import http.asyncapi.asyncApi
import http.docs.ApiInfo
import http.openapi.openApi
import kotlinx.serialization.Serializable

@Serializable data class Watch(val shelf: Int)
@Serializable data class Update(val title: String)

val health = Endpoint(Method.GET, "health", ok(text()))
val updates = Endpoint(Method.GET, "updates", ok(json.events<Update>()))
    .responseExample(exampleFlow([Update("Middlemarch")]), "new-books")
val chat = WebSocketEndpoint("chat").messages(
    receive = json<Watch>().validate("positive shelf") { it.shelf > 0 },
    send = json<Update>(),
)

val info = ApiInfo("Library", "1")
val operations: List<Operation> = [health, updates, chat]
val open = openApi(info, operations)
val async = asyncApi(info, operations)
// --8<-- [end:contracts]

// --8<-- [start:socket]
val route = chat.server {
    val watch = receive() ?: return@server
    send(Update("First book on shelf ${watch.shelf}"))
}

suspend fun firstBook(http: HttpClient): Update? = chat.client(http) {
    send(Watch(7))
    receive()
}
// --8<-- [end:socket]
