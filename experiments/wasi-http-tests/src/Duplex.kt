package impl

import http.*
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.io.bytestring.encodeToByteString

internal val duplexHandler: HttpHandler = { request ->
    when (request.path.single()) {
        "reject" -> Response(Status.ContentTooLarge)
        "whole" -> Response(Status.Ok, body = Content(request.body.toByteString()))
        "short" -> Response(Status.Ok, body = Content(request.body.chunks(), length = 2L))
        else -> Response(Status.Ok, body = Content(request.body.chunks()))
    }
}

// C3. Buffering even two known bytes deadlocks when the second awaits the first.
internal suspend fun shortResponse(client: HttpClient) {
    val read = CompletableDeferred<Unit>()
    val upload = Content(flow {
        emit("a".encodeToByteString())
        read.await()
        emit("b".encodeToByteString())
    })
    client.exchange(Request(Method.POST, ["short"], body = upload)) { response ->
        assertEquals("2", response.headers["Content-Length"])
        val observed = response.body.chunks().onEach { read.complete(Unit) }
        assertEquals("ab", Content(observed).decodeToString())
    }
}

private class SuspendedUpload(path: String) {
    val started = CompletableDeferred<Unit>()
    var released = false
        private set
    val request = Request(Method.POST, [path], body = Content(flow {
        try {
            emit("first".encodeToByteString())
            started.complete(Unit)
            awaitCancellation()
        } finally {
            released = true
        }
    }))
}

// C6. The upload cannot end on its own. Each exit must run its finally block.
internal suspend fun uploadLifetime(client: HttpClient) {
    suspend fun exercise(path: String, call: suspend SuspendedUpload.() -> Unit) {
        val upload = SuspendedUpload(path)
        upload.call()
        check(upload.released) { "Upload still running after $path" }
    }

    exercise("unread") {
        val carried = client.exchange(request) { response ->
            check(response.status == Status.Ok && response.body is Content.Stream)
            started.await()
            check(!released)
            response.body
        }
        assertFailsWith<StreamOver> { carried.toByteString() }
    }
    exercise("first") {
        client.exchange(request) {
            check(it.body.chunks().first().size > 0)
            check(released)
        }
    }
    exercise("discard") {
        client.exchange(request) {
            it.body.discard()
            check(released)
        }
    }
    exercise("throw") {
        val failure = assertFailsWith<IllegalStateException> {
            client.exchange(request) { error("block failed") }
        }
        assertEquals("block failed", failure.message)
    }
    exercise("reject") { assertEquals(Status.ContentTooLarge, client(request).status) }
    exercise("whole") {
        coroutineScope {
            val pending = launch { client(request) }
            started.await()
            pending.cancelAndJoin()
        }
    }
}
