package http.compose

import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.io.bytestring.decodeToString
import org.jetbrains.compose.web.HydrationRoot
import org.jetbrains.compose.web.dom.Body
import org.jetbrains.compose.web.dom.Head
import org.jetbrains.compose.web.dom.Html
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Title
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ComposeTest {
    @Test
    fun `a complete document escapes text and keeps UTF-8 across chunks`() {
        val long = "🍎".repeat(8193)
        val page = composeDocument {
            Html {
                Head { Title { Text("Café") } }
                Body {
                    Text("A < B & C${long}a$long")
                }
            }
        }.bytes.decodeToString()
        assertTrue(page.startsWith("<!doctype html><html><head><title>Café</title>"))
        assertContains(page, "A &lt; B &amp; C${long}a$long")
    }

    @Test
    fun `strict validation refuses duplicate hydration ids`() {
        val failure = assertFailsWith<IllegalArgumentException> {
            composeDocument(validateStrictly = true) {
                Html {
                    Body {
                        repeat(2) { HydrationRoot(it, Int::toString, hydrationId = "counter") { Text(it.toString()) } }
                    }
                }
            }
        }
        assertContains(failure.message.orEmpty(), "counter")
    }

    @OptIn(InternalComposeApi::class)
    @Test
    fun `each render disposes its snapshot even when it fails`() {
        val state = mutableStateOf("outside")
        val open = Snapshot.openSnapshotCount()
        val page = composeDocument { Html { Body { Text(state.value) } } }
        assertContains(page.bytes.decodeToString(), "outside")
        assertEquals(open, Snapshot.openSnapshotCount())
        val failure = assertFailsWith<IllegalStateException> {
            composeDocument {
                Html {
                    Body {
                        state.value = "inside"
                        Text(state.value)
                        error("failed after writing")
                    }
                }
            }
        }
        assertEquals("failed after writing", failure.message)
        assertEquals("outside", state.value)
        assertEquals(open, Snapshot.openSnapshotCount())
    }

    @Test
    fun `concurrent renders share a template key and isolate their state`() = runBlocking {
        val state = mutableStateOf(0)
        val page = composePage<Int>("count") { value ->
            Html {
                Body {
                    state.value = value
                    Text("Count ${state.value}")
                }
            }
        }
        (1..64).map { count ->
            async(Dispatchers.Default) {
                assertContains(page(count).bytes.decodeToString(), "<body>Count $count</body>")
            }
        }.awaitAll()
        assertEquals(0, state.value)
    }
}
