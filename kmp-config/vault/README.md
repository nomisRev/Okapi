# Secrets at startup

Add `../kmp-config/vault` from a sibling module. It provides three read-only sources for
[configuration](../README.md). Each call makes one retrieval and returns a snapshot. Reuse
the returned source across loads. Choosing a key, inspecting fields and rendering help never
contact a provider.

```kotlin
import arrow.core.raise.Raise
import http.HttpClient
import io.github.nomisrev.config.*

data class Database(val host: String, val password: Secret)
val database = config(string("DB_HOST").required(), secret("DB_PASSWORD").required(), ::Database)

context(_: Raise<Problems>)
suspend fun settings(client: HttpClient, token: Secret): Database {
    val credentials = hashicorpVault(client, "service/prod", token)
    return database.load(credentials overrides environment()).value
}
```

A field absent from the returned record can fall through to the environment. A denied
request, a missing remote secret or a malformed response fails acquisition. Even when
another source has higher precedence, acquiring a source is eager. Supply client timeouts
or wrap acquisition in the application's coroutine timeout. Cancellation propagates.

## AWS Secrets Manager

The [AWS Workload Credentials Provider](https://docs.aws.amazon.com/secretsmanager/latest/userguide/workload-credentials-provider.html)
runs locally. The HTTP overload sends its SSRF token to `127.0.0.1` on port 2773 by default.
The provider handles AWS credentials and signing. Pass `versionStage` to select a stage.

```kotlin
val record = awsSecretsManager(agent, "service/prod", agentToken)
val single = awsSecretsManager(agent, "service/password", agentToken, key = "DB_PASSWORD")
```

By default the SecretString must contain a JSON object. With a local key, the entire
string supplies that one field. Binary secrets are unsupported. For an existing
[AWS SDK for Kotlin client](https://docs.aws.amazon.com/sdk-for-kotlin/latest/developer-guide/kotlin_secrets-manager_code_examples.html),
pass its read operation directly. The application owns the SDK dependency and client.

```kotlin
val record = awsSecretsManager("service/prod") { id ->
    aws.getSecretValue(GetSecretValueRequest { secretId = id }).secretString
}
```

## HashiCorp Vault

Use a client bound to the trusted HTTPS origin. The [KV v2 reader](https://developer.hashicorp.com/vault/api-docs/secret/kv/kv-v2#read-secret-version)
uses the [bearer token and optional namespace](https://developer.hashicorp.com/vault/api-docs#authentication).
It reads only the inner record, excluding metadata. Supply the relative path within
the mount. The defaults are mount `secret` and the latest version.

```kotlin
val record = hashicorpVault(client, "billing/prod", token, mount = "kv", namespace = "team", version = 4)
```

## Azure Key Vault

Use a client bound to the trusted vault HTTPS origin and an Entra access token.
[Get Secret](https://learn.microsoft.com/en-us/rest/api/keyvault/secrets/get-secret/get-secret?view=rest-keyvault-secrets-2025-07-01)
reads one string. Supply a local key to rename it. Otherwise its name is the key.
Omitting the version requests the latest value.

```kotlin
val single = azureKeyVault(client, "db-password", accessToken, key = "DB_PASSWORD")
```

## Operating boundaries

- Run on a trusted server host. Use dedicated clients with redirects and request/response
  logging disabled. The raw HTTP headers, path, query and body contain sensitive data.
  Supply tokens acquired outside the source. Renew them before a subsequent read.
- HTTP reads accept a JSON response up to one MiB by default. Override `limit` in bytes
  for a larger record. The SDK callback owns its transport and size limits.
- Diagnostics use provider labels. Keep local setting names safe for display. A secret
  remains text in memory. Use `secret("KEY")` for values that must be masked when printed.
- Test with `./kotlin test -m vault`. Tests use in-memory clients and a fake SDK callback.
  They require no credentials or hosted vaults.
