# Which viewer can show the HTTP contract?

For [issue 37](../../../tools/review/design/37-interactive-docs.md), start with **Scalar** for interactive docs.
It was the only viewer in this run to show both the JSON inside a server-sent event and the first
live event while the connection was still open. Keep the document independent of the viewer.
Redoc CE is useful for a read-only reference, especially if we add AsyncAPI. Swagger UI has
the smallest download and can send requests, with some gaps in the generated examples.

## What Chrome showed

2026-12-27, Chrome 159.0.8154.113, ten documents per viewer. Each project lists OpenAPI 3.2
support in its own documentation for [Scalar](https://scalar.com/products/api-references/openapi),
[Swagger UI](https://swagger.io/blog/swagger-launches-support-for-openapi-3-2-0/) and
[Redoc CE](https://redocly.com/blog/redoc-3-release). These are observations about the
features we use, not a conformance score.

| Probe | Scalar 1.89.0 | Swagger UI 5.36.0 | Redoc CE 3.4.2 |
|---|---|---|---|
| Directory example with bearer and OAuth2 schemes | Loaded | Loaded | Loaded |
| SSE response with only `itemSchema` | Event fields and JSON including `via: bank` | Media type only | Event fields, sample `data: string` |
| Two live events | First visible before close | Both visible after close, first absent during the 2 s observation | No request client |
| NDJSON with only `itemSchema` | One example with the field | Media type only | Field and three sample records |
| Tagged `oneOf` with `allOf`, references and `const` | Sample has `iban` and required `via` | Sample lacks required `via` | Sample has both and a discriminator selector |
| Untagged `anyOf` | First branch sample | First branch sample | First branch sample |
| Recursive object | Nested objects | Sample uses a string for an object child | Nested object |
| `QUERY` | Sent | Sent | Displayed |
| `additionalOperations.PURGE` | Sent | Displayed, sent after adding `PURGE` to `supportedSubmitMethods` | Displayed |
| Bearer GET | Header received | Header received | Scheme displayed |
| Local JS and CSS, gzip level 9 | 1,416,027 bytes | 504,916 bytes | 718,703 bytes |

For SSE, [OpenAPI 3.2 §4.14.4](https://spec.openapis.org/oas/v3.2.0.html#special-considerations-for-server-sent-events)
describes the parsed event. Its `data` is a string with `contentMediaType` and `contentSchema`.
The distinction is visible here. A user copying the Scalar sample sees the serialized JSON.
Swagger UI still lists the component schemas separately. Keep the same canonical schema for all
three. For a sample where values matter, prefer an example encoded by the endpoint's own codec.

## How much can we share?

The [probe](probe.mjs) uses one HTTP handler. Only the three entries in `pages` and their
asset lists vary on the serving side. The client automation varies because the controls differ.

- Build the [OpenAPI document](../src/OpenApi.kt) once from the selected
  operations. Serve the same bytes at `./openapi.json` or write them with the page to a static
  directory. Exclude the documentation routes from the input.
- Mount an opt-in page, the document and local assets together. Resolve
  their URLs relative to that page. Apply the application's access policy to the whole mount.
  Keep credentials for trying API calls separate. The probe uses a cookie scoped to the docs
  and a dummy bearer token for the API.
- Keep the public API base separate from the docs mount. The send tests use
  `servers: [{"url":"/team/api"}]` with paths like `/books`. Use `serverPrefix`
  for proxies that strip a prefix. If the operation paths already have
  the prefix, leave it off the server URL.
- Let a viewer supply the boot code, configuration and a small list of asset names and URLs.
  Reuse [staticFiles](../../../http/src/StaticAssets.kt) for local embedded or caller-hosted files.
  Keep browser bundles optional and out of the endpoint core. No per-viewer schema model,
  serializer or endpoint DSL is needed.
- Keep OAuth redirect handling in each interactive adapter. Scalar defaults to the current
  page. Swagger UI expects a sibling `oauth2-redirect.html` which loads `oauth2-redirect.js`.
  Preserve the standard method list when enabling additional methods. Redoc CE is read-only
  and can also render AsyncAPI 3.x.

The browser blocked all external requests. With the settings in the probe, Scalar (default
fonts and telemetry disabled) and Swagger UI (validator disabled) attempted none. Redoc CE
(telemetry disabled) tried to fetch an attribution logo from `cdn.redoc.ly` and continued
without it. The download sizes exclude optional OAuth files and source maps.

## Repeat the comparison

Use Node 22, npm, installed Google Chrome, Docker and the normal project test tools. From the repository
root, run `sh scripts/test-openapi.sh --viewers`. To repeat just the rendering comparison, pass
the generated events file from the directory printed at the start of that run.

```sh
sh documentations/http-openapi/viewers/run.sh build/openapi-run.XXXXXX/events.json
```

Replace `XXXXXX` with the run's suffix. The script downloads the pinned npm archives to
`build/viewers/` with lifecycle scripts disabled. The probe uses the unchanged
[Directory example](../../../examples/example/testResources/openapi.json), the generated events document,
a copy with a prefixed server and seven isolated fixtures. The payment fixture reuses the
actual events document's `Source` schema. The loopback server holds the second event until the
browser has been inspected. In addition to the ten comparison cases, each viewer now loads
the page and document returned by the [Kotlin routes](../test@jvm/ViewerBrowserTest.kt)
under `/team/api/docs/guide`. Both interactive viewers must send `PURGE /team/api/books`
with their production configuration.

The script checks document access, initial rendering, page errors, request paths, methods,
bearer headers and the final event. It reports early event visibility and blocked URLs.
Inspect `build/viewers/{scalar,swagger,redoc}-*.txt` for the rendering comparisons above.
These are accessibility snapshots. Samples and field visibility were reviewed by hand.

## Keycloak authorization code grant

After the rendering comparison, the conformance job runs [ViewerGrantTest](../../../auth/http-oidc-tests/test/ViewerGrantTest.kt)
with [grant.mjs](grant.mjs). Netty binds a loopback port before Keycloak starts so the public
client can register the two exact callback URLs. Each viewer gets a fresh Chrome context.
The browser uses the local copies of the pinned scripts. All OAuth traffic goes to the test realm
and all API calls go to the Kotlin server.

The test checks the `profile` scope, S256 challenge, callback, code exchange and bearer request.
The API returns 401 without a token. With a token it checks Keycloak's introspection response
for the issuer, client and audience, enforces the required scope and returns `alice`.
Scalar uses the page as its callback. Swagger UI needs its redirect page and explicit
`usePkceWithAuthorizationCodeGrant`. Without that option Keycloak rejects the login with
`Missing parameter: code_challenge_method`.

To repeat just the grants after the packages have been unpacked, run

```sh
OPENAPI_VIEWER_TEST="$PWD/http-openapi/viewers/grant.mjs" \
    ./kotlin test -m http-oidc-tests -p jvm --include-classes=http.oidc.tests.ViewerGrantTest
```

## Source checks

Paths below are relative to [research-frameworks](../../../tools/review/research-frameworks/README.md).
The browser tests used the published bundles. The source checks explain their integration.

- Scalar, `63c27ef`, package version 1.89.0. Under `scalar/packages/`,
  `api-reference/src/standalone.ts` registers the browser API,
  `workspace-store/src/request-example/builder/helpers/get-example-from-schema.ts`
  serializes nested JSON content, and
  `api-client/src/v2/blocks/scalar-auth-selector-block/helpers/resolve-default-oauth2-redirect-url.ts`
  selects the callback.
- Swagger UI, `d157bfe`. Under `swagger-ui/src/core/`,
  `config/defaults.js` lists submit methods, `containers/OperationContainer.jsx` checks
  membership, `config/sources/runtime.js` sets the redirect and
  `plugins/oas32/after-load.js` selects JSON Schema 2020-12 sample generation.
- Redoc CE, `e659591`. Under `redoc/src/`, `standalone.tsx` reads HTML options,
  `adapters/openapi/register-media-type-content.ts` falls back to `itemSchema`, and
  `components/StickySidebar/RedoclyAttributionLogo.tsx` hides the logo on load failure.
  `redoc/README.md` lists the formats and distinguishes hosted Replay from CE.
