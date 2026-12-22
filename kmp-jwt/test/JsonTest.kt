package io.github.nomisrev.jwt

import kotlin.test.Test
import kotlin.test.assertEquals

class JsonTest {
    @Test
    fun `a text of the grammar of RFC 8259 is JSON`() {
        val texts = listOf(
            "{}", "[]", " { } ", "[ ]", "null", "true", "false", "\"\"", "0", "-0", "7", "-12", "10", "0.5", "-0.0", "1e9", "1E9", "1e+9", "1.25E-3",
            """{"alg":"HS256"}""", "{\"typ\":\"JWT\",\r\n \"alg\":\"HS256\"}", "\t{\n\"a\" : 1 ,\r\"b\":[ ] }\n",
            """{"a":{"b":{"c":[1,[2,[3,{}]],{"d":null}]}},"e":[true,false,null,"x",-1.5e2]}""",
            """{"a":1,"a":2}""",
            """"\" \\ \/ \b \f \n \r \t \u00e9 \uD83D\uDE00 \uAbCd"""", "\"é 😀 \u007F\"", """[""]""", """[[[[[[]]]]]]""",
            // Deeper than a parser that recurses can go.
            "[".repeat(100_000) + "]".repeat(100_000),
        )
        assertEquals(emptyList(), texts.filterNot(::isJson))
    }

    @Test
    fun `a text that is not of the grammar is not JSON`() {
        val texts = listOf(
            "", " ", "{", "}", "[", "]", "{]", "[}", "{}{}", "{} x", "[] []", "\uFEFF{}", "{}\u00A0", "\u000B{}", "\u000C[]",
            // What kotlinx.serialization reads into a tree.
            """{"a":abc}""", """{"a":01}""", """{"a":+1}""", """{"a":1.}""", """{"a":.5}""", """{"a":NaN}""", """{"a":Infinity}""",
            """{"a":0x10}""", """{"a":TRUE}""", """{"a":True}""", """{"a":'x'}""", """{"a":1300818000d}""", """{"a":1f}""", """{"a":1_000}""",
            "{\"a\":\"b\nc\"}", "{\"a\":\"b\tc\"}", "{\"a\":\"b\u0001c\"}", "{\"a\":\"b\u0000c\"}",
            // Numbers.
            "-", "- 1", "1e", "1e+", "1.e5", "1.5.5", "--1", "00", "-01", "1 2", "0x1", "1,",
            // Strings.
            "\"", "\"a", """"\x"""", """"\u12"""", """"\u12G4"""", """"\"""", "'a'", "\"a\"b\"",
            // Words.
            "nul", "nulll", "tru", "truefalse", "undefined", "None",
            // Arrays and objects.
            "[1,]", "[,1]", "[1 2]", "[1,,2]", """{"a":1,}""", """{,"a":1}""", """{"a"}""", """{"a":}""", """{"a" 1}""", """{a:1}""", """{1:1}""",
            """{"a":1 "b":2}""", """{"a":1,,"b":2}""", """{"a":[1}""", """["a":1]""", "[1]]", """{"a":1}}""", """{"a":1/*c*/}""", """{"a":1}//c""", """{"a":1 #c
            }""",
            "[".repeat(100_000),
        )
        assertEquals(emptyList(), texts.filter(::isJson))
    }
}
