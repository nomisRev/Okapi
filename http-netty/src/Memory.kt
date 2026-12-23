package http.netty

import http.BodyMemory
import io.netty.buffer.ByteBuf
import io.netty.buffer.ByteBufAllocator
import io.netty.channel.AdaptiveRecvByteBufAllocator
import io.netty.channel.RecvByteBufAllocator
import io.netty.util.UncheckedBooleanSupplier
import java.util.concurrent.atomic.AtomicLong

/** What a read takes from a connection at most while the memory is full. A handler that waits for its body goes on, slowly. */
private const val SMALL_READ = 2 * 1024

/**
 * The bytes of the bodies of requests that a server holds, over all of its connections. It is counted as the bytes arrive and not by the length that a
 * request says, which costs a client nothing. A read that is on its way is not refused, so a little more than [most] can be held.
 */
internal class ServerMemory(private val most: Long) {
    private val held = AtomicLong()

    val full: Boolean get() = held.get() >= most

    fun add(bytes: Long) {
        if (bytes != 0L) held.addAndGet(bytes)
    }

    fun remove(bytes: Long) {
        if (bytes != 0L) held.addAndGet(-bytes)
    }

    /** What one exchange reads whole. A handler can read on any thread. */
    inner class OfExchange : BodyMemory() {
        private val mine = AtomicLong()

        override fun hold(bytes: Int): Boolean {
            if (full) return false
            add(bytes.toLong())
            mine.addAndGet(bytes.toLong())
            return true
        }

        fun release() = remove(mine.getAndSet(0))
    }

    /** Netty's own allocator, but for a read while the memory is full: one of 64 KiB on each of thousands of connections is what fills the heap. */
    fun reads(): RecvByteBufAllocator {
        val adaptive = AdaptiveRecvByteBufAllocator()
        return RecvByteBufAllocator { SmallWhenFull(adaptive.newHandle() as RecvByteBufAllocator.ExtendedHandle) }
    }

    /** An [RecvByteBufAllocator.ExtendedHandle], because the epoll and kqueue transports take no other. */
    private inner class SmallWhenFull(private val netty: RecvByteBufAllocator.ExtendedHandle) :
        RecvByteBufAllocator.DelegatingHandle(netty), RecvByteBufAllocator.ExtendedHandle {
        override fun guess(): Int = if (full) minOf(netty.guess(), SMALL_READ) else netty.guess()

        override fun allocate(alloc: ByteBufAllocator): ByteBuf = if (full) alloc.ioBuffer(guess()) else netty.allocate(alloc)

        override fun continueReading(maybeMoreDataSupplier: UncheckedBooleanSupplier): Boolean = netty.continueReading(maybeMoreDataSupplier)
    }
}
