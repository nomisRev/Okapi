import experiment.run
import experiment.tables

/** `-- [table] [iterations]`: one table, or every table. Native does not say what a thread allocated: time alone. */
fun main(args: Array<String>) {
    val iterations = args.getOrNull(1)?.toInt() ?: 200_000
    for (name in args.take(1).ifEmpty { tables }) run(name, iterations) { null }
}
