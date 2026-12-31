package http

// Both spellings use the same pair constructor and Combined output as the comma form.
inline fun <I, X : Status, reified Y : Status> EndpointBuilder<I, X>.errors(status: Y) =
    pair(append(exact(status)))

inline fun <I, C, A, X : Status, reified Y : Status>
    ResponseStep<I, Authenticated<C, A>, X>.errors(status: Y) =
    pair(append(exact(status)))
