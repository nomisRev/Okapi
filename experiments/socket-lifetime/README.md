# A nullable message and the lifetime of a WebSocket

Run `sh experiments/socket-lifetime/run.sh`. It compiles the five JVM tests in a
private copy of `f214c03` and prints the outcomes. The first run downloads Ktor
CIO 3.6.1. All sockets are loopback connections. The experiment leaves the public
API unchanged. The counts below are one run. Timing can change who wins a race.

## Who closed first?

[LifetimeTest.kt](LifetimeTest.kt) runs eight calls per cell against our Netty
server. A client returning from its block initiates a close. For a drop, the
server exits by cancellation so the transport shuts down without sending Close.
The final column sends four ASCII bytes against a three-byte receive limit.

| Client | Client finishes first, server receive | Server finishes first, client receive | Server drops, client receive | Over limit, client receive |
|---|---|---|---|---|
| Netty HTTP/1.1 | 8 cancelled | 8 end | 8 ConnectionFailed | 8 ConnectionFailed |
| Netty HTTP/2 prior knowledge | 8 end | 8 end | 8 ConnectionFailed | 8 ConnectionFailed |
| JDK HTTP/1.1 | 8 cancelled | 8 end | 8 end | 8 ConnectionFailed |
| OkHttp HTTP/1.1 | 8 cancelled | 8 end | 8 ConnectionFailed | 8 ConnectionFailed |

The client block returned normally in every first-column call. For a dropped
connection, a separate JDK listener saw `onClose(1006)` and the normal control
saw `onClose(1000)`. [Our JDK listener](../../http-java/src/WebSocket.kt#L111)
discards both codes and closes the incoming channel normally. That explains why
a dropped connection can look like an ordinary end. [RFC 6455, 7.1.5 and 7.4.1](https://www.rfc-editor.org/rfc/rfc6455#section-7.1.5)
defines 1006 as a local observation when Close was missing. It must never be sent.

[Netty](../../http-netty/src/WebSocket.kt#L81) cancels the handler job on transport
close, even if a pending receive was just resumed by closing the incoming queue.
Cancellation can win that race. Removing cancellation outright would strand a
handler waiting on unrelated work. [OkHttp](../../http-okhttp/src/WebSocket.kt#L201)
also discards the received code. The [Node server](../../http-fetch/src/WebSocket.kt#L119)
relies on cancellation of the exchange. Only the JVM adapters were exercised here.

[KtorTest.kt](KtorTest.kt) compares the public Ktor CIO channels on the same server.
Four repetitions of each case gave these results.

| Initiator | incoming.receive() | receiveCatching().isClosed | closeReason | outgoing.send after close |
|---|---|---|---|---|
| Peer | ClosedReceiveChannelException | true | 1000 | CancellationException |
| Client | ClosedReceiveChannelException | true | 1000 | CancellationException |
| Drop | ClosedReceiveChannelException | true | 1006 | CancellationException |

The initiator alone did not change the exception in this sample. Read, write and
close reason reported different facets of one end. [Ktor's default session](https://github.com/ktorio/ktor/blob/3.6.1/ktor-shared/ktor-websockets/common/src/io/ktor/websocket/DefaultWebSocketSession.kt#L300-L379)
closes the incoming channel, cancels the outgoing processor's queue and separately
completes a deferred reason. Other engines and simultaneous close were not measured.

## What Kotlin channels buy us

A `ReceiveChannel<Int?>` can carry null today. Check the result before extracting it.

```kotlin
val next = incoming.receiveCatching()
if (next.isClosed) return finish(next.exceptionOrNull())
val message: Int? = next.getOrThrow()
```

`getOrNull()` would lose the distinction. The test delivers null and 42 before
reporting end. [receiveCatching](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.channels/-receive-channel/receive-catching.html)
still honours prompt cancellation. [send](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.channels/-send-channel/send.html)
can throw on closure. `trySend` can fail on backpressure too. Sending to a queue
only acknowledges handoff to that queue. Switching engines to a writer coroutine
would change what awaiting a write means. Public channel interfaces also expose
cancel, close and competing readers. [receiveAsFlow](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.flow/receive-as-flow.html)
distributes elements among collectors. In the probe, one collector took null,
the next took 42 and the third got nothing.

## Functional designs

* [http4s](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/client/shared/src/main/scala/org/http4s/client/websocket/WSClient.scala#L142-L163)
  provides a single pull in an effect, a stream derived from pulls and a separate
  close frame. Its [server pipe](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/server/shared/src/main/scala/org/http4s/server/websocket/WebSocketBuilder2.scala#L222-L236)
  composes receiving and sending. A Kotlin `Some(null)` could represent a delivered
  null, but `None` alone cannot explain termination.
* [ZIO HTTP](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/jvm/src/main/scala/zio/http/netty/WebSocketChannel.scala#L35-L82)
  exposes channel events, effectful sends and an explicit shutdown lifecycle.
  That gives protocol handlers control over lifecycle events at the cost of more matching.
* [Effect's socket](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/socket/Socket.ts#L64-L77)
  scopes the reader and writer, representing even clean closure in the typed error
  channel. This lets a receive return exactly the payload type.

[ReadTest.kt](ReadTest.kt) implements three views over the same pull using actual
Arrow and kotlinx.coroutines. It tests a JSON null followed by 42, normal close,
a failed transport, a cancelled reader and malformed JSON. The decoder is a
small JSON fixture. Session supervision and close codes still need engine work.

## Proposed contract to prototype across engines

Make the session own a single terminal outcome. Keep delivery of data separate
from the observation of the end. Use the existing endpoint declaration with
nullable body types allowed. An Arrow reading would look like this.

```kotlin
chat.server {
    while (true) {
        val command: Command? = receive()
        send(process(command))
    }
}
```

Inside the handler an implicit `Raise<SocketEnd>` serves both operations.
A second reading, `read()`, returns `Message(value)` or `End(reason)` for a caller
that wants to branch. Derive a sequential `incoming` flow from the pull. A normal
end completes the flow. A failed transport must remain observable. Allow a single
active reader and reject overlapping collection. A scoped send should await the
engine's own acceptance. Keep channels internal for engines that need queues.

The session boundary is essential. A value from receive alone cannot finish a
handler suspended on a timer. Record the end before waking waiters. Stop the
session's children using a private cancellation cause and expose the stored
outcome at the outer boundary, even if no receive was pending. Preserve external
cancellation, unexpected handler failures and codec rejections. Never swallow an
arbitrary CancellationException. Retain the first peer close code and reason,
the local close request if there was one and a transport failure if observed.
The peers can observe different codes during simultaneous close. Avoid inferring
a globally ordered initiator. Client block results must survive normal local return.

Before changing that boundary, test the same suite on JS and Wasm, a suspended
writer, a handler doing unrelated work, concurrent closes, queued final data and
external cancellation during close. Test a captured session after its scope ends
separately. That remains an API misuse (`StreamOver`).
