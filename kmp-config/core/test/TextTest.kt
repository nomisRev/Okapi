package io.github.nomisrev.config

import arrow.core.raise.recover
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

class TextTest {
    @Test fun argumentsOverrideDotenvByKey() = recover({
        val args = arguments(arrayOf("--A=first", "--A", "last", "--B=b=c", "--C="))
        val file = dotenv("# comment\r\nA=file\nD=' keep # and = '")
        val config = config(string("A").required(), string("B").required(), string("C").required(), string("D").required()) {
            a, b, c, d -> listOf(a, b, c, d)
        }
        assertEquals(listOf("last", "b=c", "", " keep # and = "), config.load(args overrides file).value)
    }) { errors: Problems -> fail(errors.report()) }

    @Test fun malformedSourcesDoNotEchoInput() {
        val env = recover({ dotenv("A=1\nTOKEN='marker"); fail() }) { e: Problems -> e.single() }
        assertEquals(Problem.Malformed(".env", 2), env)
        for (arg in listOf("marker", "--A", "--=marker")) {
            val cli = recover({ arguments(arrayOf(arg)); fail() }) { e: Problems -> e.single() }
            assertEquals(Problem.Malformed("arguments"), cli)
        }
    }
}
