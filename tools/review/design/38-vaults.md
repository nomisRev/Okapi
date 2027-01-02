# 38. Secret managers as configuration sources

Implemented in [kmp-config/vault](../../../kmp-config/vault/README.md). Eight tests passed on each
of JVM, Wasm/JS and macOS Arm64 using in-memory clients and a simulated SDK call.

The [State of Platform Engineering vol. 3 survey, p. 37](https://5890440.fs1.hubspotusercontent-na1.net/hubfs/5890440/State%20of%20Platform%20Engineering%20Volume%203/State%20of%20Platform%20Engineering%20Report%20Volume%203.pdf#page=37)
reported AWS Secrets Manager at 47%, HashiCorp Vault at 32% and Azure Key Vault at 26%.
[PeerSpot](https://www.peerspot.com/categories/secrets-management-tools) also lists these three
among its leaders. These measure different populations. Use them to pick an initial set.

## Boundary

A suspend function acquires one named secret, then returns an ordinary [Source](../../../kmp-config/README.md).
The caller supplies the client and authentication. No list, write, token renewal, background
refresh or access during help generation. Keep provider dependencies outside core.

- [AWS Secrets Manager](https://docs.aws.amazon.com/secretsmanager/latest/apireference/API_GetSecretValue.html)
  has a text field, SecretString. Read it with the caller's SDK or the
  [local AWS provider](https://docs.aws.amazon.com/secretsmanager/latest/userguide/workload-credentials-provider.html).
  Let the caller select JSON document or single key. A binary secret cannot supply text.
- [HashiCorp Vault KV v2](https://developer.hashicorp.com/vault/api-docs/secret/kv/kv-v2#read-secret-version)
  returns a record inside data.data. Keep KV metadata out of the source. Support a custom
  mount, namespace and version.
- [Azure Key Vault](https://learn.microsoft.com/en-us/rest/api/keyvault/secrets/get-secret/get-secret?view=rest-keyvault-secrets-2025-07-01)
  reads one named value with an optional version. Let the caller map a hyphenated name
  to an environment key.

## Acceptance

Use in-memory HTTP clients on JVM, macOS and Wasm to verify paths, query parameters, authentication,
version selection and values. Reusing the result makes no network call. An explicitly requested
secret that cannot be read fails the acquisition even if other settings have defaults. Test
missing, denied, malformed and oversized responses, a failed transport and cancellation. Keep
the token, remote identifier, contents and low-level exception text out of diagnostics.
