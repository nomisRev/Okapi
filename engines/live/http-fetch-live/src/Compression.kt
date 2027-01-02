@file:OptIn(ExperimentalWasmJsInterop::class)

import http.Content
import http.brotli
import http.gzip
import http.toByteString
import http.zstd
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString

internal fun compressionTests(): TestResult = runTest {
    for (coding in [gzip(), brotli(), zstd()]) {
        val text = "héllo".repeat(30000)
        val encoded = coding.encode(flowOf(text.encodeToByteString(), ByteString(), "more".encodeToByteString()))
        repeat(2) {
            val bytes = Content(encoded).toByteString()
            check(inflate(coding.name, bytes.binary()) == text + "more")
            if (coding.name == "zstd") check((bytes[5].toInt() and 255) <= 0x68)
        }
        val empty = Content(coding.encode(emptyFlow())).toByteString()
        check(inflate(coding.name, empty.binary()) == "")
        val chunks = flow {
            emit("first".encodeToByteString())
            error("The encoder waited for another chunk")
        }
        check(coding.encode(chunks).first().size > 0)
    }
}

private fun ByteString.binary() = CharArray(size) { (this[it].toInt() and 255).toChar() }.concatToString()
private fun inflate(name: String, binary: String): String = js(
    """(() => {
        const z = process.getBuiltinModule('node:zlib');
        const bytes = Uint8Array.from(binary, ch => ch.charCodeAt(0));
        const decode = { gzip: z.gunzipSync, br: z.brotliDecompressSync, zstd: z.zstdDecompressSync }[name];
        return new TextDecoder().decode(decode(bytes));
    })()""",
)
