package io.github.nomisrev.config

import arrow.core.raise.recover
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail

class EnvironmentTest {
    @Test fun processAndProperties() {
        assertEquals(System.getenv("PATH"), string("PATH").optional().loadOrThrow(environment()))
        assertEquals(System.getProperty("java.version"), string("java.version").required().loadOrThrow(systemProperties()))
    }

    @Test fun explicitFilesAreReadOnceAndMissingFilesFail() {
        val path = Files.createTempFile("config", ".env")
        val snapshot = try {
            Files.writeString(path, "KEY=value")
            recover({ dotenv(path) }) { errors: Problems -> fail(errors.report()) }
        } finally {
            Files.deleteIfExists(path)
        }
        assertEquals("value", string("KEY").required().loadOrThrow(snapshot))
        val problem = recover({
            dotenv(path)
            fail()
        }) { errors: Problems -> errors.single() }
        assertEquals(Problem.UnavailableSource(path.toString()), problem)
    }

    @Test fun missingMountedFileCanFallBackButAnUnreadableOneCannot() {
        val dir = Files.createTempDirectory("config")
        val file = dir.resolve("KEY")
        try {
            val source = mountedSecrets(dir)
            val config = secret("KEY").optional()
            assertEquals(null, config.loadOrThrow(source))
            Files.writeString(file, "key\n")
            assertEquals("key\n", config.loadOrThrow(source)?.reveal())
            Files.delete(file)
            Files.createDirectory(file)
            assertFailsWith<ConfigException> { config.loadOrThrow(source) }
            assertFailsWith<ConfigException> { secret("../KEY").optional().loadOrThrow(source) }
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(dir)
        }
    }
}
