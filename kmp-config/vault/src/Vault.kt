package io.github.nomisrev.config

import arrow.core.raise.Raise
import http.Headers
import http.HttpClient
import http.Method.GET
import http.QueryParameters
import http.Request
import kotlinx.serialization.json.JsonObject

private const val VAULT = "HashiCorp Vault"

/** Read the key/value record at one KV v2 path. [client] targets the trusted Vault origin. */
context(_: Raise<Problems>)
suspend fun hashicorpVault(
    client: HttpClient,
    path: String,
    token: Secret,
    mount: String = "secret",
    namespace: String? = null,
    version: Int? = null,
    limit: Int = 1024 * 1024,
): Source {
    // Vault HTTP API, Authentication and namespaces. KV v2, Read secret version.
    val headers = Headers.Builder().add("Authorization", "Bearer ${token.reveal()}")
    if (namespace != null) headers.add("X-Vault-Namespace", namespace)
    val query: QueryParameters = if (version == null) QueryParameters.Empty else ["version" to version.toString()]
    val segments = listOf("v1") + mount.split('/') + "data" + path.split('/')
    require(segments.none { it.isEmpty() || it == "." || it == ".." }) { "Expected a relative Vault mount and path" }
    val response = client.read(VAULT, Request(GET, segments, query, headers.build()), limit)
    val data = response["data"] as? JsonObject ?: malformed(VAULT)
    return json(data["data"] as? JsonObject ?: malformed(VAULT), VAULT)
}
