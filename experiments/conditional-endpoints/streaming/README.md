# Conditional streaming

[Streaming.kt](Streaming.kt) adds two extensions to the shared prototype.
The server selects a version before calling the responder. The producer
runs later, when the engine collects the body.

```kotlin
val route = report.responding(Failure.Unacceptable) { input, respond ->
    val selected = store.snapshot(input)
    respond.stream(CacheMetadata(Validators(selected.etag), lifetime, vary)) {
        emit(selected.render().product.encodeToByteString())
    }
}
val read = report.valueStream(client)
val check = report.streaming(client)
```

Both clients are ordinary `Streaming` values. The first takes a selection
and a block receiving the flow. The second takes a `ReadRequest` and a block
receiving `Conditional<Flow<ByteString>>`. Buffered client factories reject
this output at construction. The ordinary adapter uses the existing internal
`Streaming` constructor, so the experiment stages it inside `http`.

## What the [tests](StreamTest.kt) demonstrate

* A responder controls **when to create a flow**. It cannot keep the handler's
  transaction alive until collection. The negative control passes on 304 and
  reads a closed row on 200. Capture an immutable snapshot, or acquire a cursor
  for that exact version inside the producer and close it there. Reopening
  “latest” could send new bytes with an old tag. A late read failure interrupts
  the stream after selection. Resolve typed failures before responding.
* A 304, 412, 404 or 406 skips preparation and collection. An empty 200 can be
  cached. In-process, discarding an unread 200 starts and closes its producer.
* Early return, cancellation and producer failure release the handle and leave
  the cache unpopulated. A completed read can be replayed. A live response
  stream rejects a second collection and a read after its callback returns.
* The explicit and transformed endpoints produce identical OpenAPI documents
  and encode the same example request.

The disposable checkout admits a single streamed `text/plain` body alongside
the shared buffered JSON case. It uses the existing gzip policy. These probes
use in-process routes and simulated cursors. They do not measure transport
disconnects, test a database driver or establish a policy for arbitrary media
types, range requests or infinite event streams.
