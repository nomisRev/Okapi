package http

import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.decodeToString

// The charsets that text is read in. It is written in UTF-8 only.
//
// A label means what IANA registers it as, as http4s, Spring and Ktor read it: `iso-8859-1` is ISO-8859-1, where each byte is
// the character of its number, and not windows-1252 as a browser reads it (WHATWG Encoding). They differ in 0x80–0x9F only.
// Neither needs a table of the platform, so every platform reads them alike.

private val UTF_8: Set<String> = ["utf-8", "utf8", "unicode-1-1-utf-8", "unicode11utf8", "unicode20utf8", "x-unicode20utf8"]

/** ISO-8859-1, and US-ASCII as a part of it: a byte of 0x80 or more is not ASCII, and is read as ISO-8859-1 rather than refused. */
private val ISO_8859_1: Set<String> = [
    "iso-8859-1", "iso8859-1", "iso88591", "iso_8859-1", "iso_8859-1:1987", "iso-ir-100", "latin1", "l1", "csisolatin1", "cp819", "ibm819",
    "us-ascii", "ascii", "ansi_x3.4-1968", "us", "iso646-us", "csascii",
]

private val WINDOWS_1252: Set<String> = ["windows-1252", "x-cp1252", "cp1252"]

/** The characters of windows-1252 for the bytes 0x80 to 0x9F. The five that it leaves out are the control characters of the same number. */
private const val WINDOWS_1252_HIGH =
    "\u20AC\u0081\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0160\u2039\u0152\u008D\u017D\u008F" +
        "\u0090\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u02DC\u2122\u0161\u203A\u0153\u009D\u017E\u0178"

/** Whether [charset], in lowercase, is a label of UTF-8: `utf-8`, or `utf8` and the others that IANA registers. */
internal fun utf8(charset: String): Boolean = charset in UTF_8

/**
 * These bytes as text in [charset], the value of a `charset` parameter in lowercase: UTF-8 when it is `null`.
 * A charset that is not read here is refused with [Status.UnsupportedMediaType], and is not read as UTF-8.
 */
internal fun ByteString.decodeText(charset: String?): String = when (charset) {
    null, in UTF_8 -> decodeToString()
    in ISO_8859_1 -> CharArray(size) { i -> (this[i].toInt() and 0xFF).toChar() }.concatToString()
    in WINDOWS_1252 -> CharArray(size) { i ->
        val byte = this[i].toInt() and 0xFF
        if (byte in 0x80..0x9F) WINDOWS_1252_HIGH[byte - 0x80] else byte.toChar()
    }.concatToString()
    else -> throw Rejected(
        [Problem(In.Body, "body", false, "is in the charset $charset, and utf-8, iso-8859-1 or windows-1252 is expected", status = Status.UnsupportedMediaType)],
    )
}
