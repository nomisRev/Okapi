package http

actual fun brotli(quality: Int): ContentCoding = webCoding("br", quality)
