package http

/** Zstandard (RFC 8878, 7.2). Requires a host encoder with a bounded HTTP window (RFC 9659, 3). */
expect fun zstd(): ContentCoding
