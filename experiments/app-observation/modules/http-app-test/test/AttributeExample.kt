package observation

private data class Invitation(val id: Int, val expires: Long, val email: String)
private enum class Reason { Missing }
private data class Reminder(val invitation: Invitation?, val attempt: Int)

private val invitationFields = Attributes<Invitation>(
    AttributeKey.long("invitation.id").from { it.id.toLong() },
    AttributeKey.long("invitation.expires").from(Invitation::expires),
)
private val attempt = AttributeKey.long("reminder.attempt").from<Reminder> { it.attempt.toLong() }

fun checkAttributes() {
    var reads = 0
    val fields = Attributes<Reminder>(
        invitationFields.optional().from {
            reads++
            it.invitation
        },
        attempt,
    )
    val recorded = mutableMapOf<String, Long>()
    val writer = object : AttributeWriter {
        override fun text(name: String, value: String) = error("Unexpected text attribute $name")
        override fun long(name: String, value: Long) { recorded[name] = value }
    }
    val expected: List<String> = ["invitation.id", "invitation.expires", "reminder.attempt"]
    check(fields.keys.map { it.name } == expected)
    val reason = ErrorClassifier.from<String, Reason>("reminder.attempt") { Reason.Missing }
    val group = Attributes(fields, attempt)
    val expectedDuplicate: Set<String> = ["reminder.attempt"]
    check(group.duplicateKeys() == expectedDuplicate)
    check(Span("send", attributes = fields, error = reason).duplicateKeys() == expectedDuplicate)
    check(Span("send", error = reason, result = fields).duplicateKeys().isEmpty())
    check(Span("send", attributes = fields, error = reason, result = attempt).duplicateKeys() == expectedDuplicate)
    val failure = reason.failWhen { it == Reason.Missing }
    val duplicateType: Set<String> = ["error.type"]
    check(Span("send", attributes = ErrorClassifier.errorType, error = failure).duplicateKeys() == duplicateType)
    check(reads == 0)
    fields.writeTo(writer, Reminder(Invitation(42, 1000L, "private@example.org"), 2))
    check(reads == 1)
    check(recorded == mapOf("invitation.id" to 42L, "invitation.expires" to 1000L, "reminder.attempt" to 2L))
    recorded.clear()
    fields.writeTo(writer, Reminder(null, 3))
    check(reads == 2)
    check(recorded == mapOf("reminder.attempt" to 3L))
    println("Typed attributes passed")
}
