# Roadmap

[GitHub Issues](https://github.com/nomisRev/Okapi/issues) holds the backlog, design decisions and progress.
Start with the current design in each issue. Historical records explain earlier proposals.

## Server applications

The [application design](https://github.com/nomisRev/Okapi/issues/30) is still open. It depends on
[portable tracing and metrics](https://github.com/nomisRev/Okapi/issues/97). Follow the
[draft implementation](https://github.com/nomisRev/Okapi/pull/96) and the [host plan](https://github.com/nomisRev/Okapi/issues/69).

Revisit [request logging](https://github.com/nomisRev/Okapi/issues/31),
[health checks](https://github.com/nomisRev/Okapi/issues/32) and [request metrics](https://github.com/nomisRev/Okapi/issues/33)
once the application lifecycle settles. Keep [configuration inspection](https://github.com/nomisRev/Okapi/issues/29)
and [distribution defaults](https://github.com/nomisRev/Okapi/issues/34) separate.

## Endpoint design

- Compare [conditional writes](https://github.com/nomisRev/Okapi/issues/71) across the server, typed client and OpenAPI.
- Review [path patterns](https://github.com/nomisRev/Okapi/issues/40) alongside [empty segments and escaped slashes](https://github.com/nomisRev/Okapi/issues/45).
- Explore [typed errors and secured handlers](https://github.com/nomisRev/Okapi/issues/85).

## Parked

Resume the [Cloudflare engine](https://github.com/nomisRev/Okapi/issues/22) or [shared issuer keys](https://github.com/nomisRev/Okapi/issues/26)
when their APIs become priorities. Each issue links to its prototype branch.

The [previous roadmap](https://github.com/nomisRev/Okapi/blob/f3534edec0945f37d8bb63e7ff53adc546e1a27c/PLAN.md) preserves ideas that never reached an issue.
