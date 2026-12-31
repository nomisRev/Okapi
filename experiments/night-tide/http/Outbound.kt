package http

/** Reuse this client's transport and middleware for calls to one origin. Configure credentials on the derived client. */
fun HttpClient.at(origin: Origin): HttpClient = with({ next ->
    { request ->
        require(request.origin == null || request.origin == origin) { "Request targets a different origin" }
        next(if (request.origin == null) request.copy(origin = origin) else request)
    }
})

/** One provider must never silently supply two independent schemes, even if both use String. */
@GeneratedApi
fun <C> Group.clientSecurity(first: Security<C, Security.Kind>): Security<C, Security.Kind> {
    for (operation in operations) {
        require(operation !is Secured<*, *, *, *> || operation.security === first) {
            "A generated client needs one shared security declaration. Bind separate groups for different schemes."
        }
    }
    return first
}
