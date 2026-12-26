package http

/** RFC 9110, 8.4.1.3. Gzip for [compression]. */
expect fun gzip(): ContentCoding
