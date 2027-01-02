# 45. A route for a path with an empty segment or an escaped `/`

**Status (2026-12-25): open. Simon: "We need to fix this but can be independent".**

A path of an endpoint is a list of segments that are not empty and have no `/` in them. So no route can be at
`/team//billing`, `/team/billing/` or `/team%2Fbilling`, and a request for one of them is answered where `/team/billing` is, or not at all.

## Where it shows

RFC 9728, 3.1 puts the metadata of the resource `https://api.example/team%2Fbilling` at
`/.well-known/oauth-protected-resource/team%2Fbilling`, and a resource name may be any URL without a fragment (1.2). Our
`protectedResource(resource)` builds a route from the name, and for these three shapes it throws when it is built
(`auth/http-oauth/src/ProtectedResource.kt`), because the route would serve the document of another API. The 401 of the API still
points to the right URL; only the route is missing, and the application has to serve the document with a handler of its own.

The same holds for any endpoint an application writes: `Endpoint(GET, "a//b", …)` cannot be told from `a/b`.

## To decide

- Whether the router matches on the path as it was sent (`%2F` is not `/`, RFC 3986, 2.2), and where a segment is decoded.
- Whether an empty segment and a trailing slash are segments of a route. Compare the frameworks in `tools/review/research-frameworks/` first:
  several fold `//` and a trailing slash by default.
- How such a path is written in `Endpoint(...)`: text cannot say it when `/` splits and `%` is escaped.

When it is built, the `require` in `protectedResource(resource)` goes, with its test in `MetadataTest`.
