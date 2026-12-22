# 40. Origins said once, and paths as patterns

**Status (2026-12-22): part 1 decided, part 2 open.** Two things that `cors` and `crossOriginProtection` (issues 36 and 39) showed, which
Simon asked to design together.

## 1. An origin that `cors` lets write is said twice

Today an application whose page on another origin writes to the API says the origin to both middlewares, or every write is
refused after its preflight passed (issue 39, "`cors` origins are not trusted on their own"):

```kotlin
val app = Origin("https://app.example.com")
routes(api).with(
    cors(origins = [app], methods = [PUT]),
    crossOriginProtection(trusted = [app]),
)
```

What others do: every framework that was read keeps the two apart.

| | CORS | Cross-site protection | Shared? |
|---|---|---|---|
| Go 1.25 | none in `net/http` | `CrossOriginProtection.AddTrustedOrigin` | no |
| Django | django-cors-headers | `CSRF_TRUSTED_ORIGINS` | no; its README says to list them twice |
| Ktor | `CORS` plugin | `CSRF` plugin: `allowOrigin`, `originMatchesHost`, `checkHeader`; no `Sec-Fetch-Site`; skips `GET`, `HEAD`, `OPTIONS`; 400 | no (CSRF.kt and CSRFConfig.kt, main, import nothing of `CORS`) |
| Spring Security 7.2 | `CorsConfigurationSource` | `CsrfFilter`: a token only; skips `GET`, `HEAD`, `TRACE`, `OPTIONS` | no (CsrfFilter.java, main) |

**Decided (Simon, 2026-12-22): A, kept apart**, "I think we might also want it separate like spring/ktor". Each middleware
has its own list, and the KDoc of each says that an origin `cors` lets write is in `trusted` as well.

Options that were weighed:

- **A. As today**: two lists. Nothing to build; the KDoc and the example say it.
- **B. One value given to both**: `val origins = Origins(app)`, then `cors(origins, methods = [PUT])` and
  `crossOriginProtection(trusted = origins)`. Still two calls, one list.
- **C. One middleware for both**: `crossOrigin(origins = [app], methods = [PUT])` answers the preflight, writes the headers, and
  trusts the same origins; `crossOriginProtection` alone stays for an API that no other origin calls. No framework read does this.

## 2. Paths as patterns

A `Path` is one whole path: `"oauth" / Path.int("provider")` matches `/oauth/7` and nothing below it (`Path.matches`). That is
enough for an endpoint, and for `exempt = [callback]`, but not for:

- **A subtree**, as Go's `AddInsecureBypassPattern("/webhooks/")`: today each endpoint of it is listed.
- **A capture in a prefix that a security reads** (PLAN.md, "A capture in a path prefix as a part of a security",
  `/subscriptions/{id}/…`).
- **Middleware for a part of the API**, such as `cors` or a limit for `/admin/…` only, without a second `routes`.

To decide: whether a pattern is a `Path` with a rest (`"webhooks" / Path.rest`), a prefix that endpoints are put under
(`"subscriptions" / Path.uuid("id")` around a group of routes), or both; how a capture in the prefix reaches the block of each
endpoint; and whether `exempt` then takes patterns as well as endpoints. Simon had floated "a small path pattern dsl" for
`exempt`, then chose endpoints for it (issue 39, "Decided").
