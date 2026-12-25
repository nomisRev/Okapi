package observation

private data class Invalid(val email: String)
private enum class ValidationReason { Address }
private enum class Outcome { Created, Rejected }
private val attempts = Counter<Outcome>("invitations.attempts", "outcome")
private val created = Counter("invitations.created")

fun main() {
    checkAttributes()
    var labels = 0
    val reasons = ErrorClassifier.from<Invalid, ValidationReason>("reason", {
        labels++
        "invalid_address"
    }) { ValidationReason.Address }
    val rejected = Counter("rejected", dimension = reasons)
    val records = mutableListOf<String>()
    val recording = object : Meter {
        override fun <A> increment(counter: Counter<A>, value: A) {
            records += counter.category(value)?.label ?: counter.name
        }
    }
    context(Meter.None) { attempts.increment(Outcome.Rejected) }
    context(recording) {
        attempts.increment(Outcome.Created)
        created.increment()
        rejected.increment(Invalid("a@example.org"))
        rejected.increment(Invalid("b@example.org"))
    }
    check(labels == 1)
    val expected: List<String> = ["Created", "invitations.created", "invalid_address", "invalid_address"]
    check(records == expected)
    println("Typed counters passed")
}
