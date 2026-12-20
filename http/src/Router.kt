package http

/**
 * The routes that can answer a request, found without asking every route. It relies on what every [Route] does:
 * it answers only a request of its operation's method, with as many segments as its path and the same words where the path has words.
 * Which of those it answers is still the route's to say: a capture that does not parse is another path.
 *
 * One tree per method, one level per segment: a word goes to the node of that word, and any segment to the node of the captures.
 * The most specific route answers. Segment by segment from the left, a word comes before a capture: `/users/me` before
 * `/users/{name}`, and `/a/{b}` before `/{a}/b`. The routes that end at one node have their captures at the same segments,
 * and among them a capture of a type comes before a plain string, which takes every segment: `/users/{id: Int}` before
 * `/users/{name: String}`. Two routes that neither of these orders, and that can answer the same request, are refused: see [order].
 */
internal class Router(private val routes: Array<out Route>) {
    private class Node {
        val words = HashMap<String, Node>()
        var captures: Node? = null
        /** The indexes of the routes whose path ends here, the most specific first. */
        var ending = IntArray(0)
    }

    // By the name of the method, which is what a `Method` is at run time: a `Method` as the key would be boxed for every request.
    // In the order of the first route of each method, which is the order of `Allow`.
    private val trees = LinkedHashMap<String, Node>()

    init {
        val shared = LinkedHashSet<Node>()
        for ((index, route) in routes.withIndex()) {
            var node = trees.getOrPut(route.operation.method.name) { Node() }
            for (segment in route.operation.path.segments) {
                node = if (segment is String) node.words.getOrPut(segment) { Node() } else node.captures ?: Node().also { node.captures = it }
            }
            node.ending += index
            if (node.ending.size > 1) shared += node
        }
        for (node in shared) node.ending = order(node.ending)
    }

    // The trees again, as arrays in the same order: [allowed] walks them for every request that misses, with no iterator.
    private val methods: Array<String> = trees.keys.toTypedArray()
    private val roots: Array<Node> = trees.values.toTypedArray()

    /**
     * The routes of one node, the most specific first: they have their captures at the same segments, of other types.
     * From the left, the first segment where one capture is a plain string and the other is not puts the other first.
     * Routes that this does not order keep the order they were given, unless they can answer the same request: then
     * neither is more specific, and they are refused. `/users/{id: Int}` and `/users/{n: Long}` both take `/users/7`.
     *
     * Of the scalars of the standard library, the numbers and `Char` take the same segment, `7`, and the others take none
     * that another takes. Of a scalar of your own nothing is known, and it is taken to share no segment with another type.
     */
    private fun order(ending: IntArray): IntArray {
        val captures = ending.associateWith { index -> routes[index].operation.path.captures }
        val scalars = ending.associateWith { index -> captures.getValue(index).map { it.scalar } }
        for (i in ending.indices) for (j in i + 1 until ending.size) {
            val a = scalars.getValue(ending[i])
            val b = scalars.getValue(ending[j])
            check(specific(a, b) != 0 || !a.indices.all { overlap(a[it], b[it]) }) {
                val clash = a.indices.first { a[it] !== b[it] }
                val (one, other) = captures.getValue(ending[i])[clash] to captures.getValue(ending[j])[clash]
                "${routes[ending[i]].operation} and ${routes[ending[j]].operation} can answer the same request, and neither is more specific: " +
                    "a segment can be both ${article(one.scalar.type)}, {${one.name}}, and ${article(other.scalar.type)}, {${other.name}}."
            }
        }
        // `sortedWith` is stable: routes that are as specific keep the order they were given.
        return ending.sortedWith { x, y -> specific(scalars.getValue(x), scalars.getValue(y)) }.toIntArray()
    }

    /** Negative when [a] is the more specific, positive when [b] is, and 0 when no capture of a plain string tells them apart. */
    private fun specific(a: List<Scalar<*>>, b: List<Scalar<*>>): Int {
        for (i in a.indices) if (general(a[i]) != general(b[i])) return if (general(a[i])) 1 else -1
        return 0
    }

    private fun general(scalar: Scalar<*>): Boolean = scalar === Scalar.string

    private fun overlap(a: Scalar<*>, b: Scalar<*>): Boolean = a === b || general(a) || general(b) || (a in NUMBERS && b in NUMBERS)

    private fun article(type: String): String = if (type.first() in "aeiou") "an $type" else "a $type"

    /**
     * The index of the route of [request] when it has one candidate, which is the case for most paths: no capture next to a word.
     * [NONE] when it has none, and [SEVERAL] when [several] says which.
     */
    fun search(request: Request): Int {
        val tree = trees[request.method.name] ?: return NONE
        return single(tree, request.path, 0)
    }

    operator fun get(index: Int): Route = routes[index]

    /** Every candidate of [request], words first. Asked only when [search] found [SEVERAL]. */
    fun several(request: Request): List<Route> {
        val found = IntList()
        collect(trees.getValue(request.method.name), request.path, 0, found)
        return List(found.size) { routes[found[it]] }
    }

    /** The one candidate under [node], [NONE] when there is none, or [SEVERAL]. */
    private fun single(node: Node, path: List<String>, depth: Int): Int {
        if (depth == path.size) return when (node.ending.size) {
            0 -> NONE
            1 -> node.ending[0]
            else -> SEVERAL
        }
        val word = node.words[path[depth]]?.let { single(it, path, depth + 1) } ?: NONE
        val capture = node.captures?.let { single(it, path, depth + 1) } ?: NONE
        return when {
            word == SEVERAL || capture == SEVERAL -> SEVERAL
            word == NONE -> capture
            capture == NONE -> word
            else -> SEVERAL
        }
    }

    /**
     * The methods that have a route for [path], for the `Allow` of a 405 (RFC 9110, 15.5.6), in the order of the first
     * route of each method. A capture that does not parse is another path here too. `HEAD` follows `GET` when it has no
     * route of its own: `routes(…)` answers it with the route of `GET`. Asked only of a request that no route answered.
     */
    fun allowed(path: List<String>): List<Method> {
        // Most requests that miss have no route for any method: they allocate nothing here.
        var allowed: ArrayList<Method>? = null
        for (index in roots.indices) {
            if (!has(roots[index], path)) continue
            (allowed ?: ArrayList<Method>().also { allowed = it }) += Method(methods[index])
        }
        val found = allowed ?: return emptyList()
        val get = found.indexOf(Method.GET)
        if (get >= 0 && Method.HEAD !in found) found.add(get + 1, Method.HEAD)
        return found
    }

    /** A route under [tree] matches [path], its captures included. */
    private fun has(tree: Node, path: List<String>): Boolean = when (val only = single(tree, path, 0)) {
        NONE -> false
        SEVERAL -> IntList().also { collect(tree, path, 0, it) }.let { found -> (0 until found.size).any { routes[found[it]].operation.path.match(path) != null } }
        else -> routes[only].operation.path.match(path) != null
    }

    private fun collect(node: Node, path: List<String>, depth: Int, found: IntList) {
        if (depth == path.size) return node.ending.forEach(found::add)
        node.words[path[depth]]?.let { collect(it, path, depth + 1, found) }
        node.captures?.let { collect(it, path, depth + 1, found) }
    }

    private class IntList {
        private var items = IntArray(4)
        var size = 0
            private set

        fun add(item: Int) {
            if (size == items.size) items = items.copyOf(size * 2)
            items[size++] = item
        }

        operator fun get(index: Int): Int = items[index]
    }

    companion object {
        /** The scalars of the standard library that take the same segment: `7` is each of them. */
        private val NUMBERS: Set<Scalar<*>> = setOf(
            Scalar.byte, Scalar.short, Scalar.int, Scalar.long, Scalar.ubyte, Scalar.ushort, Scalar.uint, Scalar.ulong,
            Scalar.float, Scalar.double, Scalar.char,
        )

        const val NONE = -1
        const val SEVERAL = -2
    }
}
