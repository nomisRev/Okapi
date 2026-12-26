package http

import com.github.luben.zstd.ZstdOutputStreamNoFinalizer

/** Zstandard for `compression(zstd(), gzip())` on the JVM (RFC 8878, 7.2). */
actual fun zstd(): ContentCoding = streamCoding("zstd") { output ->
    ZstdOutputStreamNoFinalizer(output).apply {
        // RFC 9659, 3. An HTTP encoder may require a window of at most 8 MiB (2^23).
        setWindowLog(23)
        setCloseFrameOnFlush(false)
    }
}
