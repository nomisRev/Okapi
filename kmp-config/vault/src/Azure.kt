package io.github.nomisrev.config

import arrow.core.raise.Raise
import http.HttpClient
import http.Method.GET
import http.Request

private const val AZURE = "Azure Key Vault"

/** Read one text secret into [key]. [client] targets the vault and [token] is an Entra access token. */
context(_: Raise<Problems>)
suspend fun azureKeyVault(
    client: HttpClient,
    name: String,
    token: Secret,
    key: String = name,
    version: String? = null,
    limit: Int = 1024 * 1024,
): Source {
    // Azure Key Vault data plane, Get Secret (2025-07-01). Omit the version to read the latest.
    val path = listOfNotNull("secrets", name, version)
    require(path.none { it.isEmpty() || it == "." || it == ".." || '/' in it }) { "Expected a secret name and optional version" }
    val request = Request(
        GET, path, query = ["api-version" to "2025-07-01"],
        headers = ["Authorization" to "Bearer ${token.reveal()}"],
    )
    val value = client.read(AZURE, request, limit).text("value", AZURE)
    return source(AZURE, mapOf(key to value))
}
