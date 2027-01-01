package http

import kotlinx.serialization.Serializable

@Serializable
enum class ProblemKind(val code: Int) {
    Invalid(400), TooLarge(413), UnsupportedMedia(415), MissingCondition(428),
}

@Serializable
data class InputIssue(val location: String, val name: String, val kind: ProblemKind, val missing: Boolean, val detail: String)

@Serializable
data class RequestProblems(val issues: List<InputIssue>) {
    init { require(issues.isNotEmpty()) }

    // Same precedence as Endpoint.answer. Keep the individual reasons even in a mixed response.
    val code: Int get() = issues.map { it.kind.code }.distinct().singleOrNull() ?: 400
}

internal fun Problem.violation(): InputIssue {
    val kind = ProblemKind.entries.single { it.code == status.code }
    // Diagnostic strings can echo input. Expose a safe description for this controlled API.
    val detail = when (kind) {
        ProblemKind.MissingCondition -> if (name == "If-Match") "Supply the current strong ETag in If-Match and retry."
            else "Supply $name and retry."
        ProblemKind.UnsupportedMedia -> "Unsupported content type."
        ProblemKind.TooLarge -> "The request body exceeds the allowed size."
        ProblemKind.Invalid -> if (missing) "Required value is missing." else "Invalid value."
    }
    return InputIssue(location.name, name, kind, missing, detail)
}

// The normal generated constructor has already assembled the docs of all nested request parts.
@OptIn(GeneratedApi::class)
@GeneratedApi
fun EndpointInput<*, *>.requestStatuses(): List<Status> {
    val fields = input().docs
    require(fields.any { it.location != In.Path })
    require(fields.none { it.streamed }) { "This comparison handles whole requests only." }
    val statuses: Set<Status> = buildSet {
        add(Status.BadRequest)
        if (fields.any { it.location == In.Body }) {
            add(Status.ContentTooLarge)
            add(Status.UnsupportedMediaType)
        }
        for (field in fields) if (field.required) field.missingStatus?.let { add(it) }
    }
    return statuses.toList()
}

@OptIn(GeneratedApi::class)
fun <K, I> EndpointInput<K, I>.reportProblems(): EndpointBuilder<K, InputPresent, I, ErrorOne<RequestProblems>> {
    val statuses = requestStatuses()
    val cases = statuses.map { status ->
        case(status, json<RequestProblems>()).transform(
            { report ->
                require(report.code == status.code) { "The report disagrees with the response status." }
                require(report.issues.all { issue -> statuses.any { it.code == issue.kind.code } }) {
                    "The report contains an undeclared issue."
                }
                report
            },
            { report -> report },
        )
    }
    val output = oneOf<RequestProblems>(cases) { report ->
        statuses.indexOfFirst { it.code == report.code }.also { require(it >= 0) }
    }
    return errors(output.malformed { failures -> RequestProblems(failures.map { it.violation() }) })
}

fun <K, I> EndpointStart<K>.checkedParameters(input: () -> Part<I, InRequest>) =
    parameters(input).reportProblems()

fun <K, F : Function<Part<I, InRequest>>, I> EndpointPath<K, F, *>.checkedParameters(input: F) =
    parameters(input).reportProblems()
