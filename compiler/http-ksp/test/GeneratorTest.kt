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

    private fun generate(code: String): Result {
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
            KotlinSymbolProcessing(config, [PartsProvider()], Logger(refused, warned)).execute()
            val files = directory.walk().filter { it.isFile && it.extension == "kt" }.toList()
            val written = files.filter { it.name != "Source.kt" }.associate { it.name to it.readText() }
            if (refused.isNotEmpty()) return Result(refused, warned, written, [])

            val output = ByteArrayOutputStream()
            K2JVMCompiler().exec(
                PrintStream(output),
                "-no-stdlib", "-no-reflect",
                "-XXLanguage:+CompanionBlocks",
                "-classpath", classpath.joinToString(File.pathSeparator),
                "-jvm-target", System.getProperty("java.specification.version"),
                "-d", File(directory, "out/compiled").path,
                *files.map { it.path }.toTypedArray(),
            )
            val found = Regex("""([^/\\]+\.kt):(\d+):\d+: error: (.*)""")
            return Result([], warned, written, output.toString().lines().mapNotNull { found.find(it) }.map { "${it.groupValues[1]}:${it.groupValues[2]}: ${it.groupValues[3]}" })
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
        assertEquals([], result.refused + result.compiled)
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
}
