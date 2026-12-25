package observation

private enum class Outcome { Created, Rejected }
private val attempts = Counter<Outcome>("invitations.attempts", "outcome")
private val created = Counter("invitations.created")

fun main() {
    checkAttributes()
    val records = mutableListOf<String>()
    val recording = object : Meter {
        override fun <A> increment(counter: Counter<A>, value: A) {
            records += counter.label(value) ?: counter.name
        }
    }
    context(Meter.None) { attempts.increment(Outcome.Rejected) }
    context(recording) {
        attempts.increment(Outcome.Created)
        created.increment()
    }
    val expected: List<String> = ["Created", "invitations.created"]
    check(records == expected)
    println("Typed counters passed")
}
