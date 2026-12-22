# Findings in Netty 4.2.22.Final

Found while running h2spec 2.6.0 against `nettyServer` (issue 23, `http-netty/test/H2specTest.kt`). Nothing is filed. Netty leaves these checks out of
its own run of h2spec (`testsuite-http2/pom.xml`), so it knows them. `typed-http` leaves them to Netty: they block nothing.

| Finding | RFC 9113 | h2spec | What Netty does |
|---|---|---|---|
| HEADERS on a stream that is half closed (remote) is not a stream error of `STREAM_CLOSED` | 5.1 | 5.1/6 | reads the frame as trailers, and ends the stream with `PROTOCOL_ERROR` for their `:method`. Once the response is out the stream is closed and the error is `STREAM_CLOSED`: the check does not wait for the response, so it passes or fails by which came first |
| HEADERS on a closed stream is not a connection error of `STREAM_CLOSED` | 5.1 | 5.1/12 | resets the stream |
| A stream number lower than one before it is not a connection error of `PROTOCOL_ERROR` | 5.1.1 | 5.1.1/2 | serves the request |
| WINDOW_UPDATE that takes a window over 2^31-1 ends the connection with another code than `FLOW_CONTROL_ERROR` | 6.9.1 | 6.9.1/2 | sends GOAWAY with another code |

Ktor works around the first three in a `Http2FrameLogger` that throws (`Http2StreamStateValidator`, KTOR-10192, commit 1485c09 of ktorio/ktor).
That rebuilds the stream states of Netty in a hook made for logging, so it is not done here.

Run: `tack test http-netty H2specTest -p jvm`, with Docker.
