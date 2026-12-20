import experiment.run
import experiment.tables
import java.lang.management.ManagementFactory

private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

/** `-- [table] [iterations]`: one table, so that each runs in a JVM of its own; every table without one. */
fun main(args: Array<String>) {
    val iterations = args.getOrNull(1)?.toInt() ?: 200_000
    for (name in args.take(1).ifEmpty { tables }) run(name, iterations) { threads.getThreadAllocatedBytes(Thread.currentThread().threadId()) }
}
