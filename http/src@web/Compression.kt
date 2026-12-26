@file:OptIn(ExperimentalWasmJsInterop::class)

package http

import kotlin.js.Promise
import kotlinx.coroutines.await
import kotlinx.io.bytestring.ByteString

actual fun gzip(): ContentCoding = webCoding("gzip")

/**
 * Use the host's streaming encoder. Node and Deno can flush each slice. The Web
 * Compression Streams API chooses its own buffering and has no window setting.
 */
fun webCoding(name: String, quality: Int = -1): ContentCoding {
    require(if (name == "br") quality in -1..11 else quality == -1)
    val factory = encoderFactory(name, quality)
        ?: throw UnsupportedOperationException("The runtime has no compatible encoder for $name")
    return chunkCoding(name) { slices ->
        val encoder = open(factory)
        suspend fun write(input: ByteArray?) {
            val text = writeSlice(encoder, input?.let { bytes ->
                CharArray(bytes.size) { (bytes[it].toInt() and 255).toChar() }.concatToString()
            }).await().toString()
            if (text.isNotEmpty()) emit(ByteString(ByteArray(text.length) { text[it].code.toByte() }))
        }
        try {
            slices.collect { write(it) }
            write(null)
        } finally {
            close(encoder)
        }
    }
}

private fun open(factory: JsAny): JsAny = js("factory()")
private fun writeSlice(encoder: JsAny, input: String?): Promise<JsString> = js("encoder.write(input)")
private fun close(encoder: JsAny): Unit = js("encoder.close()")

private fun encoderFactory(name: String, quality: Int): JsAny? = js(
    """(() => {
        const z = globalThis.process && globalThis.process.getBuiltinModule && globalThis.process.getBuiltinModule('node:zlib');
        const c = z && z.constants;
        const bytes = text => Uint8Array.from(text, ch => ch.charCodeAt(0));
        const binary = data => {
            let text = '';
            for (let i = 0; i < data.length; i += 8192) text += String.fromCharCode.apply(null, data.subarray(i, i + 8192));
            return text;
        };
        let create, flush;
        if (name === 'gzip' && z && z.createGzip) {
            create = () => z.createGzip();
            flush = c.Z_SYNC_FLUSH;
        } else if (name === 'br' && z && z.createBrotliCompress) {
            create = () => z.createBrotliCompress(quality === -1 ? {} : { params: { [c.BROTLI_PARAM_QUALITY]: quality } });
            flush = c.BROTLI_OPERATION_FLUSH;
        } else if (name === 'zstd' && z && z.createZstdCompress && c.ZSTD_c_windowLog !== undefined) {
            // RFC 9659, 3. Bound the window to 8 MiB.
            create = () => z.createZstdCompress({ params: { [c.ZSTD_c_windowLog]: 23 } });
            flush = c.ZSTD_e_flush;
        }
        if (create) return () => {
            const stream = create();
            let pending = '', fail;
            stream.on('data', data => { pending += binary(data); });
            stream.on('error', e => fail(e));
            return {
                write(input) {
                    return new Promise((resolve, reject) => {
                        fail = reject;
                        const done = () => { resolve(pending); pending = ''; };
                        if (input === null) {
                            stream.once('end', done);
                            stream.end();
                        } else {
                            stream.write(bytes(input));
                            stream.flush(flush, done);
                        }
                    });
                },
                close() { stream.destroy(); }
            };
        };
        if (name !== 'gzip' && !(name === 'br' && quality === -1)) return null;
        const format = name === 'br' ? 'brotli' : name;
        try { new CompressionStream(format).writable.abort().catch(() => {}); } catch (error) { return null; }
        return () => {
            const stream = new CompressionStream(format);
            const writer = stream.writable.getWriter();
            let pending = '';
            const drained = stream.readable.pipeTo(new WritableStream({ write(data) { pending += binary(data); } }));
            drained.catch(() => {});
            return {
                write(input) {
                    const written = input === null ? writer.close().then(() => drained) : writer.write(bytes(input));
                    return written.then(() => {
                        const result = pending;
                        pending = '';
                        return result;
                    });
                },
                close() { writer.abort().catch(() => {}); }
            };
        };
    })()""",
)
