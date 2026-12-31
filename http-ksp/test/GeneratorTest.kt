package http.ksp

import com.google.devtools.ksp.impl.KotlinSymbolProcessing
import com.google.devtools.ksp.processing.KSPJvmConfig
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.FileLocation
import com.google.devtools.ksp.symbol.KSNode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The generator on a snippet: KSP runs it, and the Kotlin compiler compiles the snippet with what it wrote.
 * A shape that the generator cannot serve is refused with a message at the user's class, and nothing it writes fails to compile.
 */
class GeneratorTest {
    /**
     * The errors of KSP, as `line: message`, its warnings in the same form, what it wrote, by file name, and then what
     * the compiler said, as `file:line: message`.
     */
    private class Result(val refused: List<String>, val warned: List<String>, val written: Map<String, String>, val compiled: List<String>)

    private fun generate(code: String, execute: Boolean = false): Result {
        val directory = Files.createTempDirectory("generator").toFile()
        try {
            val sources = File(directory, "src").apply { mkdirs() }
            File(sources, "Source.kt").writeText("package probe\n\nimport http.*\n\n${code.trimIndent()}\n")
            val classpath = System.getProperty("java.class.path").split(File.pathSeparator).map(::File)
            val refused = ArrayList<String>()
            val warned = ArrayList<String>()
            val config = KSPJvmConfig.Builder().apply {
                moduleName = "probe"
                sourceRoots = [sources]
                libraries = classpath
                jdkHome = File(System.getProperty("java.home"))
                jvmTarget = System.getProperty("java.specification.version")
                languageVersion = "2.3"
                apiVersion = "2.3"
                projectBaseDir = directory
                outputBaseDir = File(directory, "out")
                cachesDir = File(directory, "caches")
                classOutputDir = File(directory, "out/classes")
                kotlinOutputDir = File(directory, "out/kotlin")
                javaOutputDir = File(directory, "out/java")
                resourceOutputDir = File(directory, "out/resources")
            }.build()
            KotlinSymbolProcessing(config, [PartsProvider(), ClientProvider()], Logger(refused, warned)).execute()
            val files = directory.walk().filter { it.isFile && it.extension == "kt" }.toList()
            val written = files.filter { it.name != "Source.kt" }.associate { it.name to it.readText() }
            if (refused.isNotEmpty()) return Result(refused, warned, written, [])

            val output = ByteArrayOutputStream()
            val exit = K2JVMCompiler().exec(
                PrintStream(output),
                "-no-stdlib", "-no-reflect",
                "-XXLanguage:+CompanionBlocks",
                "-classpath", classpath.joinToString(File.pathSeparator),
                "-jvm-target", System.getProperty("java.specification.version"),
                "-d", File(directory, "out/compiled").path,
                *files.map { it.path }.toTypedArray(),
            )
            val found = Regex("""([^/\\]+\.kt):(\d+):\d+: error: (.*)""")
            val compiled = output.toString().lines().mapNotNull { found.find(it) }.map { "${it.groupValues[1]}:${it.groupValues[2]}: ${it.groupValues[3]}" }
            check(exit == org.jetbrains.kotlin.cli.common.ExitCode.OK || compiled.isNotEmpty()) { output.toString() }
            if (compiled.isEmpty() && execute) java.net.URLClassLoader(
                arrayOf<java.net.URL>(File(directory, "out/compiled").toURI().toURL()), javaClass.classLoader,
            ).use { it.loadClass("probe.SourceKt").getMethod("exercise").invoke(null) }
            return Result([], warned, written, compiled)
        } finally {
            directory.deleteRecursively()
        }
    }

    private class Logger(val errors: MutableList<String>, val warnings: MutableList<String>) : KSPLogger {
        private fun at(symbol: KSNode?, message: String) = "${(symbol?.location as? FileLocation)?.lineNumber}: $message"

        override fun error(message: String, symbol: KSNode?) {
            errors += at(symbol, message)
        }

        override fun exception(e: Throwable) {
            errors += "exception: $e"
        }

        override fun logging(message: String, symbol: KSNode?) {}
        override fun info(message: String, symbol: KSNode?) {}
        override fun warn(message: String, symbol: KSNode?) {
            warnings += at(symbol, message)
        }
    }

    /** A message is at the line of the class it is about: the snippet starts at line 5 of its file. */
    private fun refused(code: String, vararg messages: String) {
        val result = generate(code)
        assertEquals([], result.compiled, "the generator wrote code that does not compile")
        assertEquals(messages.toList(), result.refused)
    }

    private fun compiles(code: String) {
        written(code)
    }

    /** What the generator wrote, by file name, for code that compiles with it. */
    private fun written(code: String): Map<String, String> {
        val result = generate(code)
        assertEquals([], result.refused + result.compiled, result.written.values.joinToString("\n"))
        return result.written
    }

    @Test
    fun `a record and its cases`() = compiles(
        """
        @Parts
        data class Page(val number: Int)

        @Cases
        sealed interface Saved {
            data class Created(val id: Int) : Saved
            data object Gone : Saved
        }

        val page = Parts.Page(number = Query.int("page"))
        val saved = Cases.Saved(created = case(Status.Created, Parts.Saved.Created(id = Header.int("Id"))), gone = case(Status.Gone).description("Removed"))
        """,
    )

    // ───────────── issue 13 ─────────────

    @Test
    fun `object branches require a bare status even when a codec has a status value type`() {
        val result = generate("""
            @Cases sealed interface Result { data object Missing : Result }
            val header = case(Status.NotFound, Header.string("Reason"))
                .transform({ Status.NotFound }, { _: Status.NotFound -> "missing" })
            val result = Cases.Result(missing = header)
        """)
        assertEquals([], result.refused)
        assertTrue(result.written.values.any { "missing: http.StatusCase<*>" in it })
        assertTrue(result.compiled.any { "StatusCase<*>" in it }, result.compiled.joinToString("\n"))
    }

    @Test
    fun `a generic sealed type is refused`() = refused(
        """
        @Cases
        sealed interface Generic<out T> {
            data class One(val value: Int) : Generic<Int>
        }
        """,
        "6: @Cases does not support a generic sealed type.",
    )

    @Test
    fun `a private constructor is refused`() = refused(
        """
        @Parts
        class Hidden private constructor(val id: Int)
        """,
        "6: @Parts needs a constructor that generated code can call: public or internal.",
    )

    @Test
    fun `an abstract class is refused`() = refused(
        """
        @Parts
        abstract class Shape(val id: Int)
        """,
        "6: @Parts does not support an abstract class: it has no instance to make.",
    )

    @Test
    fun `an inner class is refused`() = refused(
        """
        class Outer {
            @Parts
            inner class Inside(val id: Int)
        }
        """,
        "7: @Parts does not support an inner class: it needs an instance of the class around it. Leave out 'inner'.",
    )

    @Test
    fun `a protected property is refused`() = refused(
        """
        @Parts
        open class Guarded(val id: Int, protected val secret: String)
        """,
        "6: @Parts needs every constructor property to be readable by generated code.",
    )

    @Test
    fun `a private subclass of cases is refused`() = refused(
        """
        @Cases
        sealed interface Outcome {
            data object Done : Outcome
            private data class Secret(val id: Int) : Outcome
        }
        """,
        "8: @Cases needs every subclass to be one that generated code can see: public or internal.",
    )

    @Test
    fun `a value class is a record`() = compiles(
        """
        @Parts
        @JvmInline
        value class Id(val value: Int)

        val id = Parts.Id(value = Query.int("id"))
        """,
    )

    @Test
    fun `a property named like a package it calls`() = compiles(
        """
        @Parts
        data class Named(val http: Int, val probe: Int, val kotlin: Int, val record: Int)

        @Cases
        sealed interface Answer {
            data class Http(val probe: Int) : Answer
            data object Probe : Answer
            data object Kotlin : Answer
            data object OneOf : Answer
            data object Only : Answer
        }

        val named = Parts.Named(http = Query.int("a"), probe = Query.int("b"), kotlin = Query.int("c"), record = Query.int("d"))
        """,
    )

    @Test
    fun `a nested name and a top-level name with an underscore do not collide`() {
        val written = written(
            """
            @Parts
            data class Signup_Created(val id: Int)

            @Cases
            sealed interface Signup {
                data class Created(val id: Int) : Signup
            }

            val a = Parts.Signup_Created(id = Query.int("a"))
            val b = Parts.Signup.Created(id = Query.int("b"))
            """,
            )
        assertTrue("record(\"Signup_Created\"" in written.getValue("PartsOfSignup__Created.kt"))
        assertTrue("record(\"Signup.Created\"" in written.getValue("PartsOfSignup_Created.kt"))
    }

    @Test
    fun `a type that does not resolve is reported and left to the compiler`() {
        val result = generate(
            """
            @Parts
            data class Broken(val a: Missing, val b: List<AlsoMissing>)

            @Cases
            sealed interface Answer {
                data class Wrong(val a: Missing) : Answer
            }
            """,
        )
        assertEquals([], result.refused)
        assertEquals(
            [
                "6: @Parts wrote nothing for probe.Broken: the type of 'a' does not resolve.",
                "9: @Cases wrote nothing for probe.Answer: the type of 'Wrong.a' does not resolve.",
            ],
            result.warned,
        )
        assertEquals([], result.written.keys)
        assertTrue(result.compiled.isNotEmpty() && result.compiled.all { it.startsWith("Source.kt:") && "unresolved reference" in it }, result.compiled.toString())
    }

    // ───────────── found on the way ─────────────

    @Test
    fun `a class of the user named like the holder of nested classes is refused`() = refused(
        """
        class SavedParts

        @Cases
        sealed interface Saved {
            data class Created(val id: Int) : Saved
        }

        """,
        "9: @Parts names the classes nested in Saved with a generated object 'SavedParts', and the package has a class of that name. Rename that class.",
    )

    @Test
    fun `bound clients keep independent errors and move scoped contexts to decode`() {
        val generated = written("""
            val bearer = Security.bearer()
            object Office : Group() {
                val health by Endpoint.get("health").returns(Status.NoContent)
                val release by Endpoint.secured(bearer).errors(Status.Unauthorized).delete { "holds" / int("id") }
                    .errors(Status.NotFound, Status.Conflict).returns(Status.NoContent)
            }
            context(_: arrow.core.raise.Raise<Status.Unauthorized>, _: arrow.core.raise.Raise<Status.NotFound>, _: arrow.core.raise.Raise<Status.Conflict>)
            suspend fun direct(client: OfficeClient): Status.NoContent = client.release(1)
            suspend fun unread(client: OfficeClient): Int = client.release.exchange(1) { 7 }
            suspend fun health(client: OfficePublicClient): Status.NoContent = client.health()
        """)
        val source = generated.getValue("OfficeClient.kt")
        assertTrue("ScopedResponse3<`http`.`Status`.`Unauthorized`, `http`.`Status`.`NotFound`, `http`.`Status`.`Conflict`" in source, source)
        assertTrue("suspend operator fun invoke(input: `kotlin`.`Int`)" in source, source)
        assertTrue("endpoint.client" !in source, "A client must not eagerly bind value-returning operations")
    }

    @Test
    fun `every core arity generates public secured and given calls with both input markers`() {
        val errors = ["NotFound", "Conflict", "Gone", "PreconditionFailed", "TooManyRequests", "InternalServerError", "ServiceUnavailable", "GatewayTimeout", "NotImplemented"]
        val source = buildString {
            appendLine("val bearer = Security.bearer()")
            appendLine("object Matrix : Group() {")
            for (kind in ["public", "secured", "given"]) for (n in 0..9) for (input in [false, true]) {
                val name = kind + n + if (input) "Unit" else "Absent"
                val start = if (kind == "secured") "Endpoint.secured(bearer).errors(Status.Unauthorized)" else "Endpoint"
                val parameters = if (input) ".parameters { fixed(Unit) }" else ""
                val alternatives = if (n == 0) "" else ".errors(${errors.take(n).joinToString(", ") { "Status.$it" }})"
                appendLine("val $name by $start.get(\"$name\")$parameters$alternatives.returns(Status.NoContent)${if (kind == "given") ".given(Header.int(\"Version\"))" else ""}")
            }
            appendLine("}")
            for (kind in ["public", "secured", "given"]) for (n in 0..9) for (input in [false, true]) {
                val name = kind + n + if (input) "Unit" else "Absent"
                val alternatives = buildList { if (kind == "secured") add("Unauthorized"); addAll(errors.take(n)) }
                if (alternatives.isNotEmpty()) appendLine("context(${alternatives.joinToString(", ") { "_: arrow.core.raise.Raise<Status.$it>" }})")
                val args = listOfNotNull(if (input) "Unit" else null, if (kind == "given") "given = { 7 }" else null).joinToString(", ")
                appendLine("suspend fun $name(client: MatrixClient, scoped: Boolean): Status.NoContent {")
                appendLine("if (!scoped) return client.$name($args)")
                appendLine("return client.$name.exchange($args) { response: ScopedResponse${alternatives.size}<${(alternatives.map { "Status.$it" } + "Status.NoContent").joinToString(", ")}> -> response.decode() }")
                appendLine("}")
            }
            val exercises = ArrayList<String>()
            for (kind in ["public", "secured", "given"]) for (n in 0..9) for (input in [false, true]) {
                val name = kind + n + if (input) "Unit" else "Absent"
                exercises += "exercise$name()"
                val alternatives = buildList { if (kind == "secured") add("Unauthorized"); addAll(errors.take(n)) }
                appendLine("fun exercise$name() = kotlinx.coroutines.runBlocking {")
                appendLine("var status: Status = Status.NoContent")
                appendLine("val client = Matrix.client(HttpClient { Response(status) }).with(\"Ada\")")
                appendLine("for (answer in listOf<Status>(${(["NoContent"] + alternatives).joinToString(", ") { "Status.$it" }})) for (scoped in listOf(false, true)) {")
                var call = "$name(client, scoped).code"
                for (error in alternatives) call = "arrow.core.raise.recover({ $call }) { error: Status.$error -> error.code }"
                appendLine("status = answer; check(($call) == answer.code)")
                appendLine("}}")
            }
            appendLine("fun exercise() { ${exercises.joinToString("; ")} }")
        }
        val result = generate(source, execute = true)
        assertEquals([], result.refused + result.compiled)
    }

    @Test
    fun `client generation includes inherited endpoints and nested public views`() = compiles("""
        val bearer = Security.bearer()
        abstract class Base : Group() { val health by Endpoint.get("health").returns(Status.NoContent) }
        class Child : Base() {
            val secret by Endpoint.secured(bearer).errors(Status.Unauthorized).get("secret").returns(Status.NoContent)
        }
        object Parent : Group() { val child by Child() }
        suspend fun read(client: ParentPublicClient) = client.child.health.exchange { it.decode() }
        context(_: arrow.core.raise.Raise<Status.Unauthorized>)
        suspend fun secured(client: ParentClient) = client.child.secret()
    """)

    @Test
    fun `aliases and inherited generic endpoint properties retain their substitutions`() = compiles("""
        typealias NoInput<E> = Endpoint1<InputAbsent, Unit, E, Status.NoContent>
        abstract class Base<E>(endpoint: NoInput<E>) : Group() { val read by endpoint }
        object Concrete : Base<Status.NotFound>(Endpoint.get("read").errors(Status.NotFound).returns(Status.NoContent))
        context(_: arrow.core.raise.Raise<Status.NotFound>)
        suspend fun call(client: ConcreteClient) = client.read()
    """)

    @Test
    fun `mixed credential types in sibling groups are rejected before writing a parent`() {
        val result = generate("""
            class One : Group() { val read by Endpoint.secured(Security.bearer()).errors(Status.Unauthorized).get("one").returns(Status.NoContent) }
            class Two : Group() { val read by Endpoint.secured(Security.basic()).errors(Status.Unauthorized).get("two").returns(Status.NoContent) }
            object Parent : Group() { val one by One(); val two by Two() }
        """)
        assertTrue(result.refused.any { "several credential types" in it }, result.refused.toString())
        assertTrue("ParentClient.kt" !in result.written)
    }

    @Test
    fun `recursive group inventories are diagnosed`() {
        val result = generate("""
            class Loop : Group() { val child by Loop() }
        """)
        assertTrue(result.refused.any { "Recursive client group" in it }, result.refused.toString())
        assertEquals(emptyMap(), result.written)
    }

    @Test
    fun `client type names cannot overwrite user declarations`() {
        val result = generate("""
            class ApiClient
            object Api : Group() { val health by Endpoint.get("health").returns(Status.NoContent) }
        """)
        assertTrue(result.refused.any { "already declared" in it }, result.refused.toString())
        assertEquals(emptyMap(), result.written)
    }

    @Test
    fun `nested groups and internal groups have usable client names and visibility`() = compiles("""
        object Outer {
            object Api : Group() { val health by Endpoint.get("health").returns(Status.NoContent) }
        }
        internal object Internal : Group() { val health by Endpoint.get("internal").returns(Status.NoContent) }
        suspend fun nested(client: Outer_ApiClient) = client.health()
        internal suspend fun hidden(client: InternalClient) = client.health()
    """)


    @Test
    fun `client member names do not collide with generated storage or Kotlin keywords`() = compiles("""
        object Names : Group() {
            val api by Endpoint.get("api").returns(Status.NoContent)
            val transport by Endpoint.get("transport").returns(Status.NoContent)
            val _clientApi by Endpoint.get("private-name").returns(Status.NoContent)
            val _clientTransport by Endpoint.secured(Security.bearer()).errors(Status.Unauthorized).get("protected").returns(Status.NoContent)
            val `when` by Endpoint.get("keyword").returns(Status.NoContent)
            val read by Endpoint.get("lower").returns(Status.NoContent)
            val readCall by Endpoint.get("second").returns(Status.NoContent)
            val helper by lazy { 7 }
        }
        suspend fun call(client: NamesPublicClient) { client.api(); client.transport(); client.`when`(); client.read(); client.readCall() }
    """)

    @Test
    fun `a generated client type in a group helper does not prevent generation`() = compiles("""
        object Api : Group() {
            val health by Endpoint.get("health").returns(Status.NoContent)
            fun bind(http: HttpClient): ApiClient = client(http)
        }
    """)

    @Test
    fun `abstract group properties bind their declared public view`() = compiles("""
        abstract class Child : Group() { val health by Endpoint.get("health").returns(Status.NoContent) }
        class Concrete : Child()
        object Parent : Group() { val child: Child by Concrete() }
        suspend fun call(client: ParentClient) = client.child.health()
    """)

    @Test
    fun `a declared Nothing error context is retained`() = compiles("""
        class Api(endpoint: Endpoint1<InputAbsent, Unit, Nothing, Status.NoContent>) : Group() { val health by endpoint }
        context(_: arrow.core.raise.Raise<Nothing>)
        suspend fun call(client: ApiClient) = client.health()
    """)

    @Test
    fun `streamed success types inside payload generics expose only scoped calls`() {
        val generated = written("""
            import kotlinx.coroutines.flow.toList
            object Api : Group() {
                val events by Endpoint.get("events").returns(ok(Parts.Pair(Header.int("Version"), json.lines<Int>())))
            }
            suspend fun call(client: ApiClient) = client.events { it.second.toList() }
        """)
        assertTrue("suspend operator fun invoke(" !in generated.getValue("ApiClient.kt"))
    }


    @Test
    fun `captured reusable paths and parameter blocks have concrete client input types`() = compiles("""
        class Users(root: String) : Group() {
            private val user = Path { root / int("id") }
            val rename by Endpoint.post { user / "name" }
                .parameters { id -> Parts.Pair(id, text()) }.errors(Status.NotFound).returns(Status.NoContent)
        }
        object Api : Group() { val users by Users("users") }
        context(_: arrow.core.raise.Raise<Status.NotFound>)
        suspend fun call(client: ApiClient) = client.users.rename(1 to "Ada")
    """)

    @Test
    fun `clients wait for parts generated by the other registered processor`() = compiles("""
        @Parts data class Input(val name: String)
        object Api : Group() {
            val save by Endpoint.post("save").parameters { Parts.Input(text()) }.returns(Status.NoContent)
        }
        suspend fun call(client: ApiClient) = client.save(Input("Ada"))
    """)

}
