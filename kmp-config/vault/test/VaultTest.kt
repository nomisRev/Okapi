package io.github.nomisrev.config

import arrow.core.raise.recover
import http.Content
import http.HttpClient
import http.Method.GET
import http.Origin
import http.Request
import http.Response
import http.Status
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.fail

class VaultTest {
    private val token = Secret("provider-token")
    private val password = secret("PASSWORD").required()

    @Test fun awsAgentReturnsANestedDocumentAndIsOnlyAskedOnce() = runTest {
        val requests = mutableListOf<Request>()
        val agent = HttpClient { request ->
            requests += request
            Response(Status.Ok, body = Content("""{"SecretString":"{\"DB\":{\"PASSWORD\":\"marker\",\"SIZE\":5}}"}"""))
        }
        val snapshot = recover({
            awsSecretsManager(agent, "service/prod", token, versionStage = "AWSPREVIOUS")
        }) { problems: Problems -> fail(problems.report()) }
        val db = config(password, int("SIZE").required(), ::Pair).prefixed("DB")
        assertEquals("marker", db.loadOrThrow(snapshot).first.reveal())
        assertEquals(5, db.loadOrThrow(snapshot).second)
        assertEquals(7, db.loadOrThrow(source("env", mapOf("DB_SIZE" to "7")) overrides snapshot).second)
        val request = requests.single()
        assertEquals(GET, request.method)
        assertEquals(Origin("http://127.0.0.1:2773"), request.origin)
        assertEquals(listOf("secretsmanager", "get"), request.path)
        assertEquals("service/prod", request.query["secretId"])
        assertEquals("AWSPREVIOUS", request.query["versionStage"])
        assertEquals(token.reveal(), request.headers["X-Aws-Parameters-Secrets-Token"])
    }

    @Test fun awsSdkCanSupplyOneLiteralValue() = runTest {
        val requested = mutableListOf<String>()
        val literal = """{"not":"a document"}"""
        val snapshot = recover({
            awsSecretsManager("app/key", key = "PASSWORD") {
                requested += it
                literal
            }
        }) { errors: Problems -> fail(errors.report()) }
        assertEquals(listOf("app/key"), requested)
        assertEquals(literal, password.loadOrThrow(snapshot).reveal())
    }

    @Test fun vaultReadsOnlyTheVersionedRecord() = runTest {
        val requests = mutableListOf<Request>()
        val client = HttpClient { request ->
            requests += request
            Response(Status.Ok, body = Content("""{"data":{"data":{"PASSWORD":"marker"},"metadata":{"version":4}}}"""))
        }
        val snapshot = recover({
            hashicorpVault(client, "billing/prod", token, mount = "my/kv", namespace = "team", version = 4)
        }) { errors: Problems -> fail(errors.report()) }
        val loaded = recover({ password.load(snapshot) }) { errors: Problems -> fail(errors.report()) }
        assertEquals("marker", loaded.value.reveal())
        assertEquals("PASSWORD  HashiCorp Vault", loaded.explain())
        assertFalse("marker" in loaded.value.toString() + loaded.explain())
        assertEquals(null, int("metadata_version").optional().loadOrThrow(snapshot))
        val request = requests.single()
        assertEquals(GET, request.method)
        assertEquals(listOf("v1", "my", "kv", "data", "billing", "prod"), request.path)
        assertEquals("4", request.query["version"])
        assertEquals("Bearer provider-token", request.headers["Authorization"])
        assertEquals("team", request.headers["X-Vault-Namespace"])
    }

    @Test fun azureMapsAVersionedOrLatestValueToALocalKey() = runTest {
        val requests = mutableListOf<Request>()
        val client = HttpClient { request ->
            requests += request
            Response(Status.Ok, body = Content("""{"value":"marker","id":"internal"}"""))
        }
        val loaded = recover({
            val latest = azureKeyVault(client, "db-password", token, key = "PASSWORD")
            val pinned = azureKeyVault(client, "token", token, version = "abcd")
            config(password, secret("token").required(), ::Pair).load(latest overrides pinned)
        }) { errors: Problems -> fail(errors.report()) }
        assertEquals("marker", loaded.value.first.reveal())
        assertEquals("marker", loaded.value.second.reveal())
        assertEquals(listOf("secrets", "db-password"), requests[0].path)
        assertEquals(listOf("secrets", "token", "abcd"), requests[1].path)
        for (request in requests) {
            assertEquals(GET, request.method)
            assertEquals("2025-07-01", request.query["api-version"])
            assertEquals("Bearer provider-token", request.headers["Authorization"])
        }
    }
}
