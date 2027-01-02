# 48. Static files from a public directory

Mount an explicit directory under a path prefix on the JVM. Keep the rest of the
application reachable. Start with regular files, GET and HEAD, known lengths,
a configurable media type and no directory listing or implicit index. Stream from
the file only while the body is collected and keep blocking reads off the event loop.

The request path is already decoded. Test dot segments, escaped separators, NUL,
nested paths, symlinks, missing files, cancellation and a link swapped in after
the handler returned. Resolve each segment relative to an open directory without
following links. Only serve a trusted tree of public assets. Classpath resources,
range requests and conditional requests can follow separately.

## Use on the JVM

```kotlin
val site = routes(home).with(
    compression(gzip()),
    staticFiles(["assets"], java.nio.file.Path.of("public")),
)
```

`GET /assets/site.css` reads `public/site.css`. Every file in that tree, including
dotfiles, is public. A path under the prefix that has no file gets a 404. Other paths
reach the routes. The filesystem must support [SecureDirectoryStream](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/file/SecureDirectoryStream.html).
[PublicFilesTest](../../../engines/http-netty/test/PublicFilesTest.kt) exercises the two middlewares together.
