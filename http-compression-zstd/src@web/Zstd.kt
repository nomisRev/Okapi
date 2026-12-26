package http

actual fun zstd(): ContentCoding = webCoding("zstd")
