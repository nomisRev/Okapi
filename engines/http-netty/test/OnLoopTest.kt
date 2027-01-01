package http.netty

import io.netty.channel.DefaultEventLoop
import kotlin.test.Test
import kotlin.test.assertFalse

class OnLoopTest {
    @Test
    fun `work for a loop that has stopped is dropped`() {
        val loop = DefaultEventLoop()
        loop.shutdownGracefully(0, 0, java.util.concurrent.TimeUnit.SECONDS).syncUninterruptibly()
        var ran = false
        loop.onLoop { ran = true }
        assertFalse(ran)
    }
}
