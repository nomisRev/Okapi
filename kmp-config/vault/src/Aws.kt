package io.github.nomisrev.config

import arrow.core.raise.Raise
import http.HttpClient
import http.Method.GET
import http.Origin
import http.Port
import http.QueryParameters
import http.Request

private const val AWS = "AWS Secrets Manager"

/**
 * Read SecretString with a caller-owned AWS SDK client. Without [key] the text must be a JSON
 * object. With [key] the entire text supplies that one setting, even when it looks like JSON.
 */
context(_: Raise<Problems>)
suspend fun awsSecretsManager(
    secretId: String,
    key: String? = null,
    getSecretString: suspend (String) -> String?,
): Source {
    val value = acquire(AWS) { getSecretString(secretId) } ?: malformed(AWS)
    return awsSource(value, key)
}

context(_: Raise<Problems>)
private fun awsSource(value: String, key: String?): Source =
    if (key == null) json(value, AWS) else source(AWS, mapOf(key to value))

/**
 * Read through the AWS Workload Credentials Provider on loopback. [token] is the local
 * provider's SSRF token. Use a dedicated client with redirects and wire logging disabled.
 */
context(_: Raise<Problems>)
suspend fun awsSecretsManager(
    agent: HttpClient,
    secretId: String,
    token: Secret,
    key: String? = null,
    versionStage: String? = null,
    port: Port = Port(2773),
    limit: Int = 1024 * 1024,
): Source {
    // AWS Workload Credentials Provider, Retrieve a secret.
    val query = QueryParameters.Builder().add("secretId", secretId)
    if (versionStage != null) query.add("versionStage", versionStage)
    val request = Request(
        GET, ["secretsmanager", "get"], query.build(),
        headers = ["X-Aws-Parameters-Secrets-Token" to token.reveal()],
        origin = Origin("http://127.0.0.1:$port"),
    )
    return awsSource(agent.read(AWS, request, limit).text("SecretString", AWS), key)
}
