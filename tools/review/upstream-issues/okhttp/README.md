# OkHttp

Found while writing `http-okhttp`. Nothing is filed.

## A 304 with `Content-Length` is read as if it had a body

OkHttp 5.5.1, over HTTP/1.1. `Response.promisesBody()` (`okhttp3/internal/http/HttpHeaders.kt:237`) takes a 304 that has a
`Content-Length` or `Transfer-Encoding: chunked` for one with a body: "If the Content-Length or Transfer-Encoding headers disagree
with the response code, the response is malformed. For best compatibility, we honor the headers."

They do not disagree. A 304 may say the length of the representation that it stands for (RFC 9110, 8.6), and it ends with its head,
whatever its headers say (RFC 9112, 6.3, rule 1). So OkHttp waits for bytes that never come: the call fails with "Read timed out"
after its read timeout, 10 s by default, and the connection is lost.

`nettyServer` sent such a 304 when the handler answered one with a body, until it stopped saying a length in a 304 at all
(RFC 9110, 15.4.5). Another server that says one still meets this. Over HTTP/2 a 304 ends with the END_STREAM of its HEADERS, and
OkHttp reads it right. Ktor's client had the same fault, and fixed it in 3.6.3 (KTOR-9936).
