<!-- okapi-history-attachment:issues/15-around-parses-twice.diff -->
## Historical attachment: issues/15-around-parses-twice.diff

Original snapshot material; this is not a new review or authorization to apply the patch.

```diff
diff --git a/http/src/Endpoint.kt b/http/src/Endpoint.kt
index 8139008..4003303 100644
--- a/http/src/Endpoint.kt
+++ b/http/src/Endpoint.kt
@@ -88,7 +88,7 @@ private val Status.failed: Boolean get() = kind == Status.Kind.ClientError || ki
 
 internal fun Endpoint<*, *, *>.match(request: Request): Incoming? =
     if (request.method != method) null
-    else path.match(request.path)?.let { Incoming(it, request.query, request.headers, request.body, ::Unreadable) }
+    else path.match(request)?.let { Incoming(it, request.query, request.headers, request.body, ::Unreadable) }
 
 /** The request of a client: what the input wrote, and an `Accept` for the responses, unless the input has one. */
 internal fun Endpoint<*, *, *>.request(message: Outgoing): Request {
diff --git a/http/src/Message.kt b/http/src/Message.kt
index 050b642..92cf3d6 100644
--- a/http/src/Message.kt
+++ b/http/src/Message.kt
@@ -196,6 +196,10 @@ class Request(
      */
     val path: List<String> = if (path.size == 1 && path[0].isEmpty()) [] else path
 
+    // The captures that a path found in this request's path: `around { }` matches a route's path to know that the
+    // route answers, and the route reads them here instead of parsing them again. A copy has none. Not a part of equality.
+    internal var matched: Captured? = null
+
     // Not a data class, which cannot change what its constructor is given. These are the members that one would have.
 
     fun copy(
diff --git a/http/src/Middleware.kt b/http/src/Middleware.kt
index d294cea..c4c0fa3 100644
--- a/http/src/Middleware.kt
+++ b/http/src/Middleware.kt
@@ -50,7 +50,20 @@ fun Route.around(middleware: (Operation) -> Middleware): Route {
     // a typed capture a second time: issues/15-around-parses-twice.md says why, and what that costs.
     val route: HttpHandler = { request -> handle(request) ?: Response(Status.NotFound) }
     val wrapped = middleware(operation)(route)
-    return Route(operation) { request -> if (operation.answers(request)) wrapped(request) else null }
+    val path = operation.path
+    // A path whose captures are all plain strings parses nothing: it is checked, and kept nowhere.
+    if (!path.keeps) return Route(operation) { request -> if (operation.answers(request)) wrapped(request) else null }
+    return Route(operation) { request ->
+        if (request.method != operation.method) return@Route null
+        val captures = path.match(request) ?: return@Route null
+        request.matched = captures as Captured
+        // Only for this call: a request that is asked again is matched again.
+        try {
+            wrapped(request)
+        } finally {
+            request.matched = null
+        }
+    }
 }
 
 /** Each of these routes inside the middleware that [middleware] makes for its operation. */
diff --git a/http/src/Path.kt b/http/src/Path.kt
index 1d68041..39da000 100644
--- a/http/src/Path.kt
+++ b/http/src/Path.kt
@@ -58,10 +58,11 @@ sealed class Path<in F>(internal val segments: List<Any>) { // String | Capture<
     // For [match], once per path: the word at each segment (`null` at a capture), and the segment, name and scalar of each capture.
     private val words: Array<String?> = Array(segments.size) { segments[it] as? String }
     private val positions: IntArray = segments.indices.filter { segments[it] is Capture<*> }.toIntArray()
+    // Also which path a [Captured] is of: each path has its own.
     private val names: Array<String> = Array(positions.size) { (segments[positions[it]] as Capture<*>).name }
     private val scalars: Array<Scalar<*>> = Array(positions.size) { (segments[positions[it]] as Capture<*>).scalar }
     // A plain string is its segment: a path of those alone keeps no values, and its captures are read from the segments.
-    private val keeps: Boolean = scalars.any { it !== Scalar.string }
+    internal val keeps: Boolean = scalars.any { it !== Scalar.string }
 
     /** The captured segments by name, or `null` when the path is another one. A capture that does not parse is another path. */
     internal fun match(path: List<String>): Map<String, String>? {
@@ -107,6 +108,10 @@ sealed class Path<in F>(internal val segments: List<Any>) { // String | Capture<
         return true
     }
 
+    /** [match] of [request]'s path, or what `around { }` already matched in it. */
+    internal fun match(request: Request): Map<String, String>? =
+        request.matched?.takeIf { it.names === names } ?: match(request.path)
+
     internal fun render(captured: Map<String, String>): List<String> =
         segments.map { if (it is Capture<*>) captured.getValue(it.name) else it as String }
 
@@ -160,7 +165,7 @@ sealed class Captures<in F, T>(segments: List<Any>) : Path<F>(segments) {
  * A `LinkedHashMap` made for every request cost 56 bytes with no capture, and about 216 with two.
  */
 internal class Captured(
-    private val names: Array<String>,
+    internal val names: Array<String>,
     private val segments: Array<String?>,
     // The value of each segment, or [Refused] for one that its scalar can only parse with an exception.
     // `null` when every capture is a plain string, which is its segment.
diff --git a/http/test/RoutesTest.kt b/http/test/RoutesTest.kt
index 3358527..4138195 100644
--- a/http/test/RoutesTest.kt
+++ b/http/test/RoutesTest.kt
@@ -119,6 +119,17 @@ class RoutesTest {
         assertEquals(1, parsed)
     }
 
+    @Test
+    fun `a capture inside a middleware is parsed once`() = runTest {
+        var parsed = 0
+        val counted = Path.int("id").transform({ parsed++; it }, { it })
+        val server = routes(Endpoint(GET, "users" / counted, ok(text())).server { "user $it" }.around { { next -> next } })
+        assertEquals("user 7", server.answer(GET, "users", "7"))
+        assertEquals(1, parsed)
+        assertEquals("user 8", server.answer(GET, "users", "8"))
+        assertEquals(2, parsed)
+    }
+
     @Test
     fun `a route that matches answers even when it cannot read the request`() = runTest {
         // The path is matched, so the request is for this route: a query that is missing is a 400, and the next route is not asked.

```