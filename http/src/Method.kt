package http

import kotlin.jvm.JvmInline

/**
 * The method of a request: `Method.GET`, `Method.QUERY`, or `Method("PURGE")` for one that has no name here.
 *
 * It is a `String` at run time: a request holds the name and nothing else.
 *
 * The methods are not a closed set. A method is any token (RFC 9110, 9.1), and the registry of IANA grows,
 * so a `when` over the methods needs an `else`. A method is case-sensitive: `get` is not `GET`.
 */
@JvmInline
value class Method(val name: String) {
    init {
        require(valid(name)) { "`$name` is not a method: a method is a token (RFC 9110, 9.1)." }
    }

    /** A request of this method asks only to read: `GET`, `HEAD`, `OPTIONS`, `TRACE` (RFC 9110, 9.2.1) and `QUERY` (RFC 10008, 2). */
    val safe: Boolean
        get() = this == GET || this == HEAD || this == OPTIONS || this == TRACE || this == QUERY

    /** A request of this method can be sent again with the same effect (RFC 9110, 9.2.2): the safe ones, `PUT` and `DELETE`. */
    val idempotent: Boolean get() = safe || this == PUT || this == DELETE

    /** The name, as it is on the wire: `GET`. */
    override fun toString(): String = name

    /** The methods that the registry of IANA lists as standard. */
    companion {
        /**
         * Whether [name] is a method: one or more characters of a token (RFC 9110, 5.6.2).
         * An engine asks this of the name that came over the wire before it makes a [Method] of it.
         */
        fun valid(name: String): Boolean = name.isNotEmpty() && name.all { it.isTokenChar() }

        val GET: Method = Method("GET")
        val HEAD: Method = Method("HEAD")
        val POST: Method = Method("POST")
        val PUT: Method = Method("PUT")
        val DELETE: Method = Method("DELETE")
        val CONNECT: Method = Method("CONNECT")
        val OPTIONS: Method = Method("OPTIONS")
        val TRACE: Method = Method("TRACE")
        val PATCH: Method = Method("PATCH")
        /** A safe request with a body: a search that does not fit in a query string. */
        val QUERY: Method = Method("QUERY")
    }
}

/** `tchar` of RFC 9110, 5.6.2. */
internal fun Char.isTokenChar(): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this in "!#$%&'*+-.^_`|~"
