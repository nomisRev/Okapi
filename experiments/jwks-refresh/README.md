# JWKS refresh during rotation and outages

**Keep the shared budget from 4.11.** Any admitted lookup retrieves the whole document for
that issuer. A request for an unrelated key can discover the new key for every caller.
Reserving a read for a scheduled refresh did nothing for steady rotation in this experiment.
Splitting the budget raised the longest observed wait from 59 to 74 seconds.

There are two separate decisions. Size the refill rate for the issuer's mandatory lifetime.
If recovery right at hard expiry matters, consider holding the last read until then. That
can delay a successful refresh and keep a retired key usable for longer. Keep this optional
policy out of the default until there is an availability requirement that justifies it.

## What the Kotlin verifier did

[Three JVM probes](RefreshProbe.kt) used signed ES256 tokens, an in-memory HTTP issuer
and a controlled clock against [the verifier](../../kmp-jwt/src/Jwks.kt#L194) and
[HTTP revalidation](../../http/src/RevalidatingGet.kt) (then `http-jwt/src/Revalidation.kt` at `f214c03`).

* A cold read installed A at second 0. An unrelated key X triggered nine conditional
  reads through second 9, each answered with 304. The issuer published A+B at 10.
  B returned `KeysUnavailable` through 59. At 60, **X got the next read**. It installed A+B,
  returned `UnknownKey` for X and let B verify immediately without another GET.
  A stayed usable throughout with the defaults.
* With `Cache-Control: max-age=15, must-revalidate`, A became unavailable at 24,
  fifteen seconds after the last validation. The healthy issuer could be read again
  at 60. That left a 36-second gap for a known key.
* In a separate outage the last success was at 7. The issuer replaced A with B at 8 and
  stayed unreachable through 906. A still worked at 906. At 907 the document expired
  and both keys were unavailable even though the issuer had recovered. The failed
  read at 900 had used the last credit. At 960, X fetched B and verification resumed.
  Failed reads never moved the hard deadline.

## Comparing the policies

[The model](simulate.py) runs one verifier for one issuer. It starts with A at second 0.
Requests are sequential at whole seconds with zero latency. In busy runs X goes first
every second. B is requested every second from publication until it works. A successful
read always returns the current complete set or validates an unchanged set. The test
uses distinct key IDs and overlaps A and B except during the explicit removal experiment,
following [OpenID Connect Core §10.1.1](https://openid.net/specs/openid-connect-core-1_0.html#RotateSigKeys)
for normal rotation. The read budgets are local choices.

The [4.11 bucket](../../kmp-jwt/src/Jwks.kt#L116) starts with ten reads including the cold load,
restores one every 60 seconds and waits one second after failure. Refresh is due after
300 seconds and the hard limit is 900 seconds. A due refresh still needs a caller.

* **Reserve one** holds the last read until refresh is due. Any caller can use it then.
* **Split 9+1** gives ordinary reads nine credits and a 75-second refill. Due refreshes
  get one credit every 300 seconds and can borrow ordinary credits. Total capacity and
  aggregate refill rate match 4.11. The allocation is illustrative.
* **Gap** delays early miss reads for the given seconds after successful validation.
  **After miss** applies the delay only after a successful early refresh that still
  lacked the requested key. A cold load or due refresh clears that delay.
* **Protect expiry** holds the last credit only when the next refill would arrive
  after the hard deadline. It releases that credit at expiry.

Delays are in seconds. Triples give median / nearest-rank p95 / maximum over all tested
start times. GETs count reads including conditional checks, with X and then A every
second and no rotation, in the first 10 and 1,200 seconds including the cold load.

| Policy | GETs 10s | GETs 20m | Quiet | After one | Busy | Recovery | Old accepted | Delay after 907 | Strict unavailable |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 4.11 | 10 | 29 | 0/0/0 | 0 | 29.5/56/59 | 29.5/56/59 | 899 | 53 | 891 |
| reserve one | 9 | 28 | 0/0/0 | 0 | 29.5/56/59 | 26/53/59 | 899 | 53 | 877 |
| split 9+1 | 9 | 24 | 0/0/0 | 0 | 37/71/74 | 29/61/67 | 899 | 0 | 892 |
| gap 5 | 2 | 29 | 0/1/4 | 3 | 29.5/56/59 | 29.5/56/59 | 897 | 53 | 855 |
| gap 30 | 1 | 29 | 0/26/29 | 28 | 29.5/56/59 | 29.5/56/59 | 892 | 53 | 765 |
| gap 60 | 1 | 20 | 29.5/56/59 | 58 | 29.5/56/59 | 29.5/56/59 | 892 | 53 | 765 |
| reserve + gap 5 | 2 | 28 | 0/1/4 | 3 | 29.5/56/59 | 27/54/59 | 897 | 53 | 845 |
| gap 60 after miss | 2 | 21 | 0/0/0 | 59 | 29.5/56/59 | 29.5/56/59 | 893 | 53 | 835 |
| protect expiry | 10 | 29 | 0/0/0 | 0 | 29.5/56/59 | 29.5/56/59 | 899 | 0 | 877 |

* **Quiet** publishes B at each possible second from 1 through 60 without X.
  **After one** sends X once at 1 and publishes B at 2.
* **Busy** varies publication from 900 through 1199 during sustained misses.
  **Recovery** publishes A+B at 8 during an outage starting at 8, varies the first
  healthy second from 250 through 369 and measures from recovery.
* **Old accepted** counts seconds A remained usable after removal at 8 during the
  long outage. **Delay after 907** measures from recovery at 907 until B works.
  **Strict unavailable** counts known-key failures in 1,199 checks with a 15-second
  mandatory lifetime, X first each second, a healthy issuer and no rotation.

A five-second gap cut the initial burst from ten reads to two. It still used 29 reads
over 20 minutes and delayed some quiet rotations by four seconds. Waiting a minute
after a confirmed miss preserved immediate quiet rotation but delayed B by 59 seconds
after just one unrelated miss.

### Does holding a read until expiry help?

| Recovery near expiry | At 900 | At 907 | At 908 | All 900–959 |
|---|---:|---:|---:|---:|
| 4.11 | 0 | 53 | 52 | 29.5/56/59 |
| protect expiry | 7 | 0 | 52 | 22.5/49/52 |

Varying the first healthy second around the same 907 deadline shows the trade.
If the issuer recovers at 900, holding the read delays B and keeps A usable seven
seconds longer. If it recovers at 907, holding the read saves 53 seconds. A recovery at
908 misses both opportunities. No policy extends the document past hard expiry.

### Can a strict issuer stay available?

| Strict 15s lifetime | Refill interval | GETs 20m | Known key unavailable |
|---|---:|---:|---:|
| 4.11 | 60 | 29 | 891 |
| 4.11 | 15 | 89 | 0 |
| gap 15 | 15 | 80 | 0 |

A 15-second mandatory lifetime needs at least 80 successful validations in 20 minutes
even with no misses. The default budget allows at most 29. No rearrangement can close
that gap. The Kotlin probe confirmed the first two rows. For this issuer, setting
[`retry = 15.seconds`](../../http-jwt/src/Jwks.kt#L45) restored availability at the cost of
60 extra GETs. The final row models also pacing misses. Size the budget per issuer and
allow for HTTP age, network delays and failures in a real deployment.

These timings describe this schedule. They give no general upper bound for intermittent
traffic, concurrent requests, stale upstream responses, reused key IDs or outages. The
model excludes explicit `read()`, transport retries, one-use documents and independent
component instances. A future host cache should preserve the original validation time
on a cache hit and isolate issuers. Test those properties and refresh coordination
across instances separately.

## Reference implementations

Source review at the [indexed revisions](../../research-frameworks/README.md).
Links below use those local checkouts. The simulations compare our proposed policies.
We did not benchmark these libraries.

| Implementation | What controls an issuer read |
|---|---|
| Nimbus JOSE + JWT | The [builder](../../research-frameworks/nimbus-jose-jwt/src/main/java/com/nimbusds/jose/jwk/source/JWKSourceBuilder.java#L81) defaults to a five-minute cache and 30-second refresh-ahead. The [limiter](../../research-frameworks/nimbus-jose-jwt/src/main/java/com/nimbusds/jose/jwk/source/RateLimitedJWKSetSource.java#L90) admits the opening call and one more per 30-second window anchored on that call. Retries can change wire counts. |
| Spring Security | The servlet [NimbusJwtDecoder JWK set URI builder](../../research-frameworks/spring-security/oauth2/oauth2-jose/src/main/java/org/springframework/security/oauth2/jwt/NimbusJwtDecoder.java#L458) turns off Nimbus refresh-ahead and rate limiting. It uses Nimbus caching when the supplied Spring cache is a no-op. |
| Auth0 jwks-rsa-java | The [builder](../../research-frameworks/jwks-rsa-java/src/main/java/com/auth0/jwk/JwkProviderBuilder.java#L39) defaults to five keys for ten hours. The [cache wraps the limiter](../../research-frameworks/jwks-rsa-java/src/main/java/com/auth0/jwk/JwkProviderBuilder.java#L219). Its [bucket](../../research-frameworks/jwks-rsa-java/src/main/java/com/auth0/jwk/BucketImpl.java#L83) holds ten provider calls and restores one per minute. Caching by key changes which calls reach it. |
| Microsoft IdentityModel | [Automatic and requested refresh](../../research-frameworks/identitymodel-dotnet/src/Microsoft.IdentityModel.Tokens/BaseConfigurationManager.cs#L44) default to 12 hours and five minutes respectively. The [background path](../../research-frameworks/identitymodel-dotnet/src/Microsoft.IdentityModel.Protocols/Configuration/ConfigurationManager.cs#L492) allows a first request early and permits only one active retrieval. [ASP.NET Core](../../research-frameworks/aspnetcore-security/src/Security/Authentication/JwtBearer/src/JwtBearerHandler.cs#L232) can request refresh on a missing signing key. |
| oauth4webapi | The document [expires at 300 seconds](../../research-frameworks/oauth4webapi/src/index.ts#L3281). [No matching candidate](../../research-frameworks/oauth4webapi/src/index.ts#L3362) triggers a new read only when the document is at least 60 seconds old. |
| Quarkus OIDC | The [forced refresh interval](../../research-frameworks/quarkus/extensions/oidc/runtime/src/main/java/io/quarkus/oidc/runtime/OidcTenantConfig.java#L1268) defaults to ten minutes. The [provider](../../research-frameworks/quarkus/extensions/oidc/runtime/src/main/java/io/quarkus/oidc/runtime/OidcProvider.java#L633) records the attempt before fetching, so a failed attempt also starts the interval. |
| ZITADEL OIDC | The [remote key set](../../research-frameworks/zitadel-oidc/pkg/client/rp/jwks.go#L222) shares an in-flight request. With a TTL, [failure after expiry](../../research-frameworks/zitadel-oidc/pkg/client/rp/jwks.go#L263) moves expiry forward by [ten seconds](../../research-frameworks/zitadel-oidc/pkg/client/rp/jwks.go#L64). We keep failure backoff separate from the key lifetime. |

## Reproduce from the repository root

Run the JVM probes in a disposable copy so they can use the existing `http-jwt` fixtures
without adding an experiment to the normal test suite.

```sh
python3 experiments/jwks-refresh/simulate.py
scratch=$(mktemp -d)
git archive HEAD | tar -xf - -C "$scratch"
cp experiments/jwks-refresh/RefreshProbe.kt "$scratch/http-jwt/test/"
(cd "$scratch" && ./kotlin test -m http-jwt -p jvm --include-classes=http.jwt.RefreshProbe)
```
