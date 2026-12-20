package http

import arrow.core.Tuple4
import arrow.core.Tuple5
import arrow.core.Tuple6
import arrow.core.Tuple7
import arrow.core.Tuple8
import arrow.core.Tuple9
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

class PartTest {
    private data class Name(val value: String)

    private enum class Sort { Name, Age }

    private fun Outgoing.wire(): List<Any?> = listOf(captures, query.build(), headers.build(), body)

    private fun Part<*, *>.documented(): List<List<Any>> = docs.map { listOf(it.location, it.name, it.type, it.required) }

    private fun <A> Part<A, *>.readsBack(value: A): Boolean = read(sent(value).arrives()) == value

    /** Two parts that cannot be told apart: on the wire, in what they read, and in the documentation. */
    private fun <A> assertAlike(left: Part<A, *>, right: Part<A, *>, vararg values: A) {
        assertEquals(left.documented(), right.documented())
        for (value in values) {
            assertEquals(left.sent(value).wire(), right.sent(value).wire())
            assertEquals(left.read(left.sent(value).arrives()), right.read(left.sent(value).arrives()))
        }
    }

    @Test
    fun `a part reads back what it writes`() {
        for (value in listOf(0, 7, -3)) assertEquals(true, Query.int("page").readsBack(value))
        for (value in listOf("", "a b")) assertEquals(true, Header.string("X-Name").readsBack(value))
        for (value in listOf(emptyList(), listOf(1, 2))) assertEquals(true, json<List<Int>>().readsBack(value))
        for (value in listOf(1, 42)) assertEquals(true, Path.int("id").part().readsBack(value))
        for (value in listOf(null, 5)) assertEquals(true, Query.int("page").optional().readsBack(value))
        for (value in listOf(1, 9)) assertEquals(true, Query.int("page").default(1).readsBack(value))
        for (value in listOf(null, "x")) assertEquals(true, json<String>().optional().readsBack(value))
    }

    @Test
    fun `an absent optional and a default are not sent`() {
        assertEquals(Outgoing().wire(), Query.int("page").optional().sent(null).wire())
        assertEquals(Outgoing().wire(), Query.int("page").default(1).sent(1).wire())
        assertEquals(Outgoing().wire(), json<String>().optional().sent(null).wire())
        assertEquals(["page" to "2"], Query.int("page").default(1).sent(2).query.build())
    }

    @Test
    fun `every scalar of the standard library reads back what it writes`() {
        fun <A> Scalar<A>.readsBack(vararg values: A) {
            for (value in values) assertEquals(true, Query("x", this).readsBack(value), "$type: $value")
        }
        Scalar.string.readsBack("", "a b")
        Scalar.boolean.readsBack(true, false)
        Scalar.char.readsBack('a', ' ')
        Scalar.byte.readsBack(Byte.MIN_VALUE, 0, Byte.MAX_VALUE)
        Scalar.short.readsBack(Short.MIN_VALUE, 0, Short.MAX_VALUE)
        Scalar.int.readsBack(Int.MIN_VALUE, 0, Int.MAX_VALUE)
        Scalar.long.readsBack(Long.MIN_VALUE, 0, Long.MAX_VALUE)
        Scalar.ubyte.readsBack(UByte.MIN_VALUE, UByte.MAX_VALUE)
        Scalar.ushort.readsBack(UShort.MIN_VALUE, UShort.MAX_VALUE)
        Scalar.uint.readsBack(UInt.MIN_VALUE, UInt.MAX_VALUE)
        Scalar.ulong.readsBack(ULong.MIN_VALUE, ULong.MAX_VALUE)
        Scalar.float.readsBack(0f, 1.5f, -2.25f)
        Scalar.double.readsBack(0.0, 0.1, -1e300)
        Scalar.uuid.readsBack(Uuid.parse("123e4567-e89b-12d3-a456-426614174000"))
        Scalar.instant.readsBack(Instant.parse("2026-12-19T10:15:30Z"), Instant.fromEpochMilliseconds(1))
        Scalar.duration.readsBack(Duration.ZERO, 90.minutes, 1500.milliseconds)
        Scalar.enum<Sort>().readsBack(Sort.Name, Sort.Age)

        // The query, the headers and the path have a function for each of them.
        assertEquals(true, Header.uuid("X-Request").readsBack(Uuid.parse("123e4567-e89b-12d3-a456-426614174000")))
        assertEquals(true, Query.enum<Sort>("sort").default(Sort.Name).readsBack(Sort.Age))
        assertEquals(true, Path.instant("since").part().readsBack(Instant.parse("2026-12-19T10:15:30Z")))
    }

    @Test
    fun `a value that is not of the type says so in the same words on every platform`() {
        fun Part<*, *>.refuses(value: String): String? =
            assertFailsWith<Rejected> { read(Query.string("x").sent(value).arrives()) }.message
        assertEquals("""query 'x': "ten" is not an integer""", Query.int("x").refuses("ten"))
        assertEquals("""query 'x': "300" is not a byte""", Query.byte("x").refuses("300"))
        assertEquals("""query 'x': "-1" is not an unsigned integer""", Query.uint("x").refuses("-1"))
        assertEquals("""query 'x': "yes" is not a boolean""", Query.boolean("x").refuses("yes"))
        assertEquals("""query 'x': "ab" is not one character""", Query.char("x").refuses("ab"))
        assertEquals("""query 'x': "1.5.2" is not a double""", Query.double("x").refuses("1.5.2"))
        assertEquals("""query 'x': "abc" is not a UUID""", Query.uuid("x").refuses("abc"))
        assertEquals("""query 'x': "yesterday" is not an instant""", Query.instant("x").refuses("yesterday"))
        assertEquals("""query 'x': "1h" is not a duration""", Query.duration("x").refuses("1h"))
        assertEquals("""query 'x': "Size" is not one of Name, Age""", Query.enum<Sort>("x").refuses("Size"))
    }

    @Test
    fun `a number is read in the one spelling that it is written in`() {
        fun Scalar<*>.reads(text: String): Boolean = accepts(text)
        for (text in listOf("12", "0", "-12", "2147483647", "-2147483648")) assertEquals(true, Scalar.int.reads(text), text)
        // `/users/012`, `/users/+12` and `/users/١٢` are not `/users/12`.
        for (text in listOf("012", "+12", "-0", "00", "-", "", " 12", "12 ", "١٢", "1_000", "2147483648")) assertEquals(false, Scalar.int.reads(text), text)
        for (scalar in listOf(Scalar.byte, Scalar.short, Scalar.long)) assertEquals(false, scalar.reads("+1"), scalar.type)
        for (scalar in listOf(Scalar.ubyte, Scalar.ushort, Scalar.uint, Scalar.ulong)) {
            assertEquals(true, scalar.reads("7"), scalar.type)
            for (text in listOf("+7", "07", "-0", "-7")) assertEquals(false, scalar.reads(text), "${scalar.type}: $text")
        }
        // A fraction is a JSON number, and finite.
        for (text in listOf("0", "-0", "1.5", "-0.25", "1e3", "1E-3", "2.5e+10")) assertEquals(true, Scalar.double.reads(text), text)
        for (text in listOf("NaN", "Infinity", "-Infinity", "1d", "1f", "0x1p3", " 1", "1 ", "+1", "01", ".5", "1.", "1e", "1e+", "1e999", "")) {
            assertEquals(false, Scalar.double.reads(text), text)
            assertEquals(false, Scalar.float.reads(text), text)
        }
        assertEquals(false, Scalar.float.reads("1e39"))
        assertEquals("""query 'x': "NaN" is not a double""", assertFailsWith<Rejected> { Query.double("x").read(Query.string("x").sent("NaN").arrives()) }.message)
    }

    @Test
    fun `a uuid is read in either case and with its dashes`() {
        val uuid = Uuid.parse("123e4567-e89b-12d3-a456-426614174000")
        assertEquals(uuid, Scalar.uuid.parse("123E4567-E89B-12D3-A456-426614174000"))
        assertEquals(false, Scalar.uuid.accepts("123e4567e89b12d3a456426614174000"))
        assertEquals("123e4567-e89b-12d3-a456-426614174000", Scalar.uuid.render(uuid))
    }

    @Test
    fun `an instant is read as ISO 8601 with an offset and a fraction of a second`() {
        // Many texts are one instant (RFC 3339, 5.6): a rule in front of the server that keys on the text can tell them apart.
        val instant = Instant.parse("2026-12-19T10:15:30Z")
        for (text in listOf("2026-12-19T10:15:30Z", "2026-12-19T11:15:30+01:00", "2026-12-19T10:15:30.000Z", "2026-12-19t10:15:30z")) {
            assertEquals(instant, Scalar.instant.parse(text), text)
        }
        assertEquals("2026-12-19T10:15:30Z", Scalar.instant.render(instant))
    }

    @Test
    fun `a parameter that comes more than once is a list`() {
        val tags = Query.string("tag").list()
        assertEquals(["tag" to "a", "tag" to "b"], tags.sent(listOf("a", "b")).query.build())
        assertEquals(true, tags.readsBack(listOf("a", "b")))
        assertEquals(listOf(listOf<Any>(In.Query, "tag", "list of string", false)), tags.documented())

        // No value is the empty list, and the empty list sends none.
        assertEquals(emptyList(), tags.read(Outgoing().arrives()))
        assertEquals(Outgoing().wire(), tags.sent(emptyList()).wire())

        // A set is a list without its order and without a value twice.
        val ids = Query.int("id")
        assertEquals(setOf(1, 2), ids.set().read(ids.list().sent(listOf(1, 2, 1)).arrives()))

        // Every value that does not parse is a problem.
        val wrong = tags.sent(listOf("1", "x", "y")).arrives().let { Incoming(it.captures, QueryParameters.Builder().apply { it.query.forEach { _, value -> add("id", value) } }.build(), it.headers, it.body) }
        assertEquals("""query 'id': "x" is not an integer; query 'id': "y" is not an integer""", assertFailsWith<Rejected> { ids.list().read(wrong) }.message)

        // A parameter that is not a list has one value.
        val twice = assertFailsWith<Rejected> { ids.read(ids.list().sent(listOf(1, 2)).arrives()) }
        assertEquals("query 'id': has 2 values, and one is expected", twice.message)
        assertEquals("query 'id': has 2 values, and one is expected", assertFailsWith<Rejected> { ids.optional().read(ids.list().sent(listOf(1, 2)).arrives()) }.message)
    }

    @Test
    fun `the name of a header is the same name in any case`() {
        val message = Incoming(emptyMap(), [], ["if-match" to "v1", "ACCEPT" to "a", "accept" to "b"], Content.Empty)
        assertEquals("v1", Header.string("If-Match").read(message))
        assertEquals(listOf("a", "b"), Header.string("Accept").list().read(message))
        // A query parameter is another one in another case.
        assertEquals(null, Query.string("Page").optional().read(Incoming(emptyMap(), ["page" to "1"], [], Content.Empty)))
    }

    @Test
    fun `a header that is a list is read from its lines and from the commas in a line`() {
        fun arrives(vararg lines: String) = Incoming(emptyMap(), [], Headers.of(*lines.map { "Accept" to it }.toTypedArray()), Content.Empty)
        val accept = Header.string("Accept").list()
        // Two lines, and the one line that `fetch` and a proxy make of them.
        assertEquals(listOf("a", "b"), accept.read(arrives("a", "b")))
        assertEquals(listOf("a", "b"), accept.read(arrives("a, b")))
        assertEquals(listOf("a", "b", "c", "d"), accept.read(arrives("a,b", " c ", ",d,,")))
        // A comma inside quotes is a character of its value, and the quotes are too.
        assertEquals(listOf("\"a,b\"", "W/\"c\\\",d\"", "e"), accept.read(arrives("\"a,b\", W/\"c\\\",d\",e")))
        // A header that is one value is the whole line, and a query is never cut.
        assertEquals("a, b", Header.string("Accept").read(arrives("a, b")))
        assertEquals(listOf("a,b"), Query.string("tag").list().read(Incoming(emptyMap(), ["tag" to "a,b"], [], Content.Empty)))
    }

    @Test
    fun `transform changes the type and nothing else`() {
        // The wire and the documentation are those of the part underneath.
        val name = Query.string("name").transform(::Name, Name::value)
        assertEquals(Query.string("name").documented(), name.documented())
        assertEquals(Query.string("name").sent("Ada").wire(), name.sent(Name("Ada")).wire())
        assertEquals(Name("Ada"), name.read(Query.string("name").sent("Ada").arrives()))

        // With two functions that do nothing, it is the part underneath.
        assertAlike(Query.int("page").transform({ it }, { it }), Query.int("page"), 0, 7)
        assertAlike(json<String>().transform({ it }, { it }), json(), "", "x")
        assertAlike(Path.int("id").transform({ it }, { it }).part(), Path.int("id").part(), 1, 42)
        val pair = Parts.Pair(Query.int("page"), Header.string("X-Name"))
        assertAlike(pair.transform({ it }, { it }), pair, 1 to "a")

        // Two in a row are one, of the two functions after each other.
        val text: (Int) -> String = Int::toString
        val number: (String) -> Int = String::toInt
        for (part in listOf<Part<Int, *>>(Query.int("n"), json<Int>(), Path.int("n").part(), Query.int("n").default(0))) {
            assertAlike(
                part.transform(text, number).transform(::Name, Name::value),
                part.transform({ Name(text(it)) }, { number(it.value) }),
                Name("0"), Name("12"),
            )
        }
    }

    @Test
    fun `a transformed part reads back what it writes when to undoes from`() {
        // `to(from(b)) == b` for every name.
        assertEquals(true, Query.string("name").transform(::Name, Name::value).readsBack(Name("Ada")))
        // Halving loses the odd numbers: `to(from(3))` is 2. The part still reads and writes, and 3 does not come back.
        val doubled = Query.int("n").transform({ it * 2 }, { it / 2 })
        assertEquals(true, doubled.readsBack(4))
        assertNotEquals(3, doubled.read(doubled.sent(3).arrives()))
    }

    @Test
    fun `a value that transform refuses is a malformed message`() {
        val positive = Query.int("n").transform({ require(it > 0) { "must be positive" }; it }, { it })
        val refused = assertFailsWith<Rejected> { positive.read(Query.int("n").sent(0).arrives()) }
        assertEquals("query 'n': must be positive", refused.message)
        // Absent is still absent, and not a refusal.
        assertEquals(null, positive.optional().read(Outgoing().arrives()))

        // On a record the problem is about all of its parts.
        val range = Parts.Pair(Query.int("from"), Query.int("to"))
            .transform({ require(it.first <= it.second) { "from is after to" }; it }, { it })
        assertEquals(true, range.readsBack(1 to 2))
        val unordered = assertFailsWith<Rejected> { range.read(range.sent(2 to 1).arrives()) }
        assertEquals("query 'from': from is after to; query 'to': from is after to", unordered.message)
    }

    @Test
    fun `a segment that transform refuses is another path`() {
        val even = Path.int("n").transform({ require(it % 2 == 0); it }, { it })
        assertEquals(mapOf("n" to "4"), ("numbers" / even).match(listOf("numbers", "4")))
        assertEquals(null, ("numbers" / even).match(listOf("numbers", "3")))
    }

    @Test
    fun `nesting records changes the type and not the wire`() {
        val a = Query.int("a")
        val b = Header.string("b")
        val c = json<String>()
        val left = Parts.Pair(Parts.Pair(a, b), c)
        val right = Parts.Pair(a, Parts.Pair(b, c))
        val flat = Parts.Triple(a, b, c)
        assertEquals(flat.documented(), left.documented())
        assertEquals(flat.documented(), right.documented())
        val wire = flat.sent(Triple(1, "x", "y")).wire()
        assertEquals(wire, left.sent((1 to "x") to "y").wire())
        assertEquals(wire, right.sent(1 to ("x" to "y")).wire())
        val message = flat.sent(Triple(1, "x", "y")).arrives()
        assertEquals((1 to "x") to "y", left.read(message))
        assertEquals(1 to ("x" to "y"), right.read(message))

        // The input of an endpoint without one is a part that is not on the wire, and a record with it adds nothing.
        assertAlike(Parts.Pair(a, constant(Unit)).transform({ it.first }, { it to Unit }), a, 0, 7)
        assertAlike(Parts.Pair(constant(Unit), a).transform({ it.second }, { Unit to it }), a, 0, 7)
    }

    @Test
    fun `a record reads all of its parts`() {
        val both = Parts.Pair(Query.int("a"), Query.int("b"))
        val wrong = Parts.Pair(Query.string("a"), Query.string("b")).sent("x" to "y").arrives()
        assertEquals(listOf("a", "b"), assertFailsWith<Rejected> { both.read(wrong) }.problems.map { it.name })
        assertEquals(listOf("a", "b"), assertFailsWith<Rejected> { both.read(Outgoing().arrives()) }.problems.map { it.name })
    }

    @Test
    fun `more than three parts are a tuple that is read and written by position`() {
        val four = Parts.Tuple4(Query.int("a"), Header.string("b"), Query.boolean("c"), json<String>())
        assertEquals(listOf("a", "b", "c", "body"), four.docs.map { it.label.substringAfter(' ') })
        assertEquals(true, four.readsBack(Tuple4(1, "x", true, "y")))
        // The same wire as the pairs that it could be nested from.
        val nested = Parts.Pair(Parts.Pair(Query.int("a"), Header.string("b")), Parts.Pair(Query.boolean("c"), json<String>()))
        assertEquals(nested.sent((1 to "x") to (true to "y")).wire(), four.sent(Tuple4(1, "x", true, "y")).wire())

        val names = "abcdefghi".map { it.toString() }
        val q = names.map { Query.int(it) }
        val nine = Parts.Tuple9(q[0], q[1], q[2], q[3], q[4], q[5], q[6], q[7], q[8])
        assertEquals(true, nine.readsBack(Tuple9(1, 2, 3, 4, 5, 6, 7, 8, 9)))
        // Every part that is missing is reported, as for any record.
        assertEquals(names, assertFailsWith<Rejected> { nine.read(Outgoing().arrives()) }.problems.map { it.name })
        assertEquals(true, Parts.Tuple5(q[0], q[1], q[2], q[3], q[4]).readsBack(Tuple5(1, 2, 3, 4, 5)))
        assertEquals(true, Parts.Tuple6(q[0], q[1], q[2], q[3], q[4], q[5]).readsBack(Tuple6(1, 2, 3, 4, 5, 6)))
        assertEquals(true, Parts.Tuple7(q[0], q[1], q[2], q[3], q[4], q[5], q[6]).readsBack(Tuple7(1, 2, 3, 4, 5, 6, 7)))
        assertEquals(true, Parts.Tuple8(q[0], q[1], q[2], q[3], q[4], q[5], q[6], q[7]).readsBack(Tuple8(1, 2, 3, 4, 5, 6, 7, 8)))
    }
}
