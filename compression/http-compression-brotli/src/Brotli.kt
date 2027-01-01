package http

/**
 * Brotli (RFC 7932, 9). Use [quality] 0 through 11, or -1 for the host default.
 * On Web hosts without node:zlib only -1 is available, where supported.
 */
expect fun brotli(quality: Int = 4): ContentCoding
