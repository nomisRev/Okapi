package example

import arrow.core.Either
import arrow.core.raise.either
import arrow.core.raise.withError
import http.HttpClient
import http.invoke
import kotlinx.coroutines.flow.toList

// Compiled, and not run: each line is a call whose types the compiler has to find by itself.

context(_: HttpClient)
suspend fun inferred() {
    // An endpoint that cannot fail needs no `Raise`.
    val up: String = health()
    val page: List<User> = UserApi.list(Page(size = 2))

    // `either { }` finds the error type from the call, also when the call is not its last statement.
    val one: Either<ApiError, User> = either { UserApi.get(9) }
    val two: Either<ApiError, User> = either {
        val user = UserApi.get(1)
        UserApi.rename(user.id to NewUser("Ada L."))
    }
    val three: Either<ApiError, User> = either { shout(2) }

    // The error of the API becomes the error of the caller where the two meet.
    val mine: Either<String, User> = either { withError({ e: ApiError -> e.show() }) { UserApi.get(9) } }

    // A stream is read in a block, as with `client(http)`.
    val all: List<User> = UserApi.export { users -> users.toList() }
}
