package http

/**
 * The routes that can answer a request, found without asking every route. It relies on what every [Route] does:
 * it answers only a request of its operation's method, with as many segments as its path and the same words where the path has words.
 * Which of those it answers is still the route's to say: a capture that does not parse is another path.
 *
 * One tree per method, one level per segment: a word goes to the node of that word, and any segment to the node of the captures.
 * The candidates of a request are tried word before capture, segment by segment from the left: `/users/me` before `/users/{name}`,
 * and `/a/{b}` before `/{a}/b`, as OpenAPI says. Routes of one shape, `/users/{id}` and `/users/{name}`, end at the same node
 * and are tried in the order they were given.
 */
internal class Router(private val routes: Array<out Route>) {
    private class Node {
        val words = HashMap<String, Node>()
        var captures: Node? = null
        /** The indexes of the routes whose path ends here, in order. */
        var ending = IntArray(0)
    }

    // By the name of the method, which is what a `Method` is at run time: a `Method` as the key would be boxed for every request.
    private val trees = HashMap<String, Node>()

    init {
        for ((index, route) in routes.withIndex()) {
            var node = trees.getOrPut(route.operation.method.name) { Node() }
            for (segment in route.operation.path.segments) {
                node = if (segment is String) node.words.getOrPut(segment) { Node() } else node.captures ?: Node().also { node.captures = it }
            }
            node.ending += index
        }
    }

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
        const val NONE = -1
        const val SEVERAL = -2
    }
}
