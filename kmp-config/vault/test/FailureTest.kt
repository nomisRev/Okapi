package io.github.nomisrev.config

import arrow.core.raise.Raise
import arrow.core.raise.recover
import http.ConnectionFailed
import http.Content
import http.HttpClient
import http.Response
import http.Status
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.fail

class FailureTest {
    private val marker = "sensitive-marker"
    private val token = Secret(marker)

    private suspend fun failure(read: suspend context(Raise<Problems>) () -> Source): Problem =
        recover({
            read().let { fail("Expected the requested secret to fail") }
        }) { errors: Problems ->
            assertFalse(marker in errors.report() + errors)
            errors.single()
        }

    @Test fun anExplicitSecretCannotDisappearBehindADefault() = runTest {
        for (status in listOf(Status.Forbidden, Status.NotFound, Status.InternalServerError)) {
            val client = HttpClient { Response(status, body = Content(marker)) }
            assertIs<Problem.UnavailableSource>(failure { azureKeyVault(client, marker, token) })
        }
        val offline = HttpClient { throw ConnectionFailed(marker) }
        assertIs<Problem.UnavailableSource>(failure { hashicorpVault(offline, marker, token) })
        assertIs<Problem.UnavailableSource>(failure { awsSecretsManager(marker) { error(marker) } })
    }

    @Test fun wrongShapesAndInvalidTextFailWithoutParserDetails() = runTest {
        fun client(text: String) = HttpClient { Response(Status.Ok, body = Content(text)) }
        val binary = client("""{"SecretBinary":"$marker"}""")
        assertIs<Problem.Malformed>(failure { awsSecretsManager(binary, marker, token) })
        assertIs<Problem.Malformed>(failure { awsSecretsManager(marker) { marker } })
        assertIs<Problem.Malformed>(failure { awsSecretsManager(marker) { null } })
        val metadata = client("""{"data":{"metadata":{"value":"$marker"}}}""")
        assertIs<Problem.Malformed>(failure { hashicorpVault(metadata, marker, token) })
        for (text in listOf(marker, "[]", """{"value":12}""", """{"value":null}""")) {
            assertIs<Problem.Malformed>(failure { azureKeyVault(client(text), marker, token) })
        }
        val invalid = HttpClient {
            Response(Status.Ok, body = Content(flow {
                emit("{\"value\":\"".encodeToByteString())
                emit(ByteString(0xFF.toByte()))
                emit("\"}".encodeToByteString())
            }))
        }
        assertIs<Problem.Malformed>(failure { azureKeyVault(invalid, marker, token) })
    }

    @Test fun stopReadingAsSoonAsAChunkExceedsTheLimit() = runTest {
        var count = 0
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow {
                repeat(5) {
                    count++
                    emit("1234".encodeToByteString())
                }
            }))
        }
        assertIs<Problem.Malformed>(failure { azureKeyVault(client, marker, token, limit = 7) })
        assertEquals(2, count)
    }

    @Test fun cancellationReachesTheCaller() = runTest {
        val cancelled = HttpClient { throw CancellationException() }
        assertFailsWith<CancellationException> { failure { hashicorpVault(cancelled, marker, token) } }
        assertFailsWith<CancellationException> { failure { awsSecretsManager(marker) { throw CancellationException() } } }
    }
}
