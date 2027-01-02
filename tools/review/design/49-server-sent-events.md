# 49. Server-sent events with metadata

Keep `json.events<T>()` as a flow of data. Add a typed event with a name, ID and
retry delay for callers that need them, on the same streaming decoder. Follow
[HTML 9.2.5–6](https://html.spec.whatwg.org/multipage/server-sent-events.html)
for line endings, the leading BOM, dispatch, persistent IDs and retry hints.
A client call still represents one HTTP exchange. A reconnect policy and storing
the last ID across calls are separate from framing. Check arbitrary network cuts,
empty and unfinished events, comments and field injection.

## A typed feed

```kotlin
val feed = Endpoint(GET, "feed", ok(json.serverSentEvents<Int>()))
val route = feed.server { flowOf(ServerSentEvent(1, event = "tick", id = "7")) }
```

[ServerSentEventTest](../../../http/test/ServerSentEventTest.kt) reads the same endpoint
with a typed client. The ID and retry hint persist within a connection. Sending
`id = ""` clears the ID. A comment or a retry hint alone emits no data.

[EngineContract](../../../engines/http-engine-tests/src/EngineContract.kt) runs the typed feed
over every HTTP engine. Its producer waits for the reader to see the first
event before emitting the second. Another producer runs until the reader
leaves after one event. The test waits for the producer's cleanup before
shutting down the server.
