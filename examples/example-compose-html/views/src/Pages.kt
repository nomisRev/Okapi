package pages

import http.Endpoint
import http.Method.GET
import http.Path
import http.Query
import http.Status
import http.case
import http.compose.composePage
import http.div
import http.html
import http.ok
import http.target
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Body
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.Head
import org.jetbrains.compose.web.dom.Html
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Title

val detail = Endpoint(GET, "users" / Path.int("id"), ok(html), case(Status.NotFound, html))
val search = Endpoint(GET, "search", ok(html)) { Query.string("q") }

data class User(val id: Int, val name: String)
data class Results(val query: String, val users: List<User>)

val profile = composePage<User>("profile") { user ->
    Html {
        Head { Title { Text(user.name) } }
        Body {
            H1 { Text(user.name) }
            A(href = search.encode(user.name).target()) { Text("Search by name") }
        }
    }
}

val missing = composePage<Int>("missing") { id ->
    Html {
        Head { Title { Text("Not found") } }
        Body { H1 { Text("No user with ID $id") } }
    }
}

val results = composePage<Results>("results") { model ->
    Html {
        Head { Title { Text("Search") } }
        Body {
            H1 { Text("Results for ${model.query}") }
            for (user in model.users) {
                P { A(href = detail.encode(user.id).target()) { Text(user.name) } }
            }
        }
    }
}
