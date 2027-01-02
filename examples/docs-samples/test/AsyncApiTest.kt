package samples.asyncapi

import kotlinx.serialization.json.jsonObject
import kotlin.test.*

class AsyncApiTest {
    @Test fun `one list describes three HTTP paths and two channels`() {
        assertSame(chat, route.operation)
        assertEquals(3, open.getValue("paths").jsonObject.size)
        assertEquals(2, async.getValue("channels").jsonObject.size)
        val actions: Set<String> = ["getUpdates_send", "getChat_receive", "getChat_send"]
        assertEquals(actions, async.getValue("operations").jsonObject.keys)
    }
}
