package http

/**
 * Framing limits shared by [multipart] and [multipartStream]. Each request starts a new count.
 *
 * @param maxParts Total number of sections, including unknown and repeated names. Pass null for no count limit.
 * @param maxHeaderBytes Bytes per section's header block, including its terminating empty line.
 * @param maxPaddingBytes Spaces and tabs allowed after each incoming delimiter. The writer emits no padding.
 */
data class MultipartLimits(
    val maxParts: Int? = 1024,
    val maxHeaderBytes: Int = 16 * 1024,
    val maxPaddingBytes: Int = 1024,
) {
    init {
        require(maxParts == null || maxParts > 0) { "maxParts must be positive or null" }
        require(maxHeaderBytes > 0) { "maxHeaderBytes must be positive" }
        require(maxPaddingBytes >= 0) { "maxPaddingBytes cannot be negative" }
    }

    internal fun checkCount(count: Long) {
        if (maxParts != null && count > maxParts) {
            badMultipart("more than $maxParts multipart sections", Status.ContentTooLarge)
        }
    }

    internal fun headersTooLarge(): Nothing =
        badMultipart("multipart section headers exceed $maxHeaderBytes bytes", Status.ContentTooLarge)
}
