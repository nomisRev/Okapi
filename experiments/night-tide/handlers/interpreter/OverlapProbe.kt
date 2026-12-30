package probe

import http.*
import http.direct.Endpoint
import http.direct.returns

private typealias Alias = Unit
private sealed interface Parent
private object Child : Parent
private object Sibling : Parent
private interface Left
private interface Right
private object Both : Left, Right
private class Box<T>
private class Out<out T>

private fun <T> payload(status: Status): Output<T> = case(status, text()).transform({ error("compile only") }, { _: T -> "" })
private val secured = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized)
private val unit = Endpoint.secured(Security.bearer()).errors(payload<Unit>(Status.Unauthorized))

private fun valid() {
    Endpoint.get("zero").returns(Status.NoContent)
    Endpoint.get("one").errors(Status.NotFound).returns(Status.NoContent)
    Endpoint.post { "input" / int("key") }.errors(payload<Int>(Status.NotFound)).returns(case(Status.Ok, fixed(1)))
    secured.get("zero").returns(Status.NoContent)
    secured.get("one").errors(Status.NotFound).returns(Status.NoContent)
    secured.get("two").errors(case(Status.NotFound), case(Status.Conflict)).returns(Status.NoContent)
    secured.get("three").errors(case(Status.NotFound), case(Status.Conflict), case(Status.Gone)).returns(Status.NoContent)
    secured.get("siblings").errors(payload<Child>(Status.NotFound), payload<Sibling>(Status.Gone)).returns(Status.NoContent)
    secured.get("boxes").errors(payload<Box<Child>>(Status.NotFound), payload<Box<Parent>>(Status.Gone)).returns(Status.NoContent)
    secured.get("lists").errors(payload<List<String>>(Status.NotFound), payload<List<Int>>(Status.Gone)).returns(Status.NoContent)
    // Error types must not be compared to the principal, credential, input or success slots.
    Endpoint.secured(Security.bearer()).errors(payload<String>(Status.Unauthorized))
        .post("same-other-slots").parameters { text() }.returns(case(Status.Ok, text()))
}

private fun ambiguous() {
    unit.get("unit").errors(payload<Unit>(Status.NotFound)).returns(Status.NoContent) // overlap: authentication error (Unit)|business error #1 (Unit)
    unit.get("alias").errors(payload<Alias>(Status.NotFound)).returns(Status.NoContent) // overlap: authentication error (Unit)|business error #1 (Unit)
    unit.get("hidden").errors(Status.NotFound).errors(payload<Unit>(Status.Gone)).returns(Status.NoContent) // overlap: authentication error (Unit)|business error #2 (Unit)
    Endpoint.get("pair").errors(payload<Unit>(Status.NotFound), payload<Unit>(Status.Gone)).returns(Status.NoContent) // overlap: business error #1 (Unit)|business error #2 (Unit)
    Endpoint.get("nonadjacent").errors(payload<Unit>(Status.NotFound), case(Status.Conflict), payload<Unit>(Status.Gone)).returns(Status.NoContent) // overlap: business error #1 (Unit)|business error #3 (Unit)
    secured.get("parent").errors(payload<Parent>(Status.NotFound), payload<Child>(Status.Gone)).returns(Status.NoContent) // overlap: business error #1 (Parent)|business error #2 (Child)
    secured.get("reverse").errors(payload<Child>(Status.NotFound), payload<Parent>(Status.Gone)).returns(Status.NoContent) // overlap: business error #1 (Child)|business error #2 (Parent)
    secured.get("covariant").errors(payload<Out<Child>>(Status.NotFound), payload<Out<Parent>>(Status.Gone)).returns(Status.NoContent) // overlap: business error #1 (Out<Child>)|business error #2 (Out<Parent>)
    secured.get("star").errors(payload<Box<*>>(Status.NotFound), payload<Box<Child>>(Status.Gone)).returns(Status.NoContent) // overlap: business error #1 (Box<*>)|business error #2 (Box<Child>)
    secured.get("nullable").errors(payload<String?>(Status.NotFound), payload<String>(Status.Gone)).returns(Status.NoContent) // overlap: business error #1 (String?)|business error #2 (String)
    secured.get("wide").errors(payload<Status>(Status.Gone)).returns(Status.NoContent) // overlap: authentication error (Status.Unauthorized)|business error #1 (Status)
    secured.get("null").errors(payload<Int?>(Status.NotFound), payload<String?>(Status.Gone)).returns(Status.NoContent) // overlap: business error #1 (Int?)|business error #2 (String?)
    secured.get("only-null").errors(payload<Nothing?>(Status.NotFound), payload<String?>(Status.Gone)).returns(Status.NoContent) // overlap: business error #1 (Nothing?)|business error #2 (String?)
    val prefix = errors(payload<Parent>(Status.NotFound), payload<Sibling>(Status.Conflict))
    Endpoint.post { "reused" / int("key") }.errors(prefix).errors(case(Status.Gone)).returns(Status.NoContent) // overlap: business error #1 (Parent)|business error #2 (Sibling)
}

private fun securedBindings(endpoint: DirectSecured1<String, InputAbsent, Unit, Parent, Child, Status.NoContent>, http: HttpClient,
                            auth: Authentication<String, String, Parent>) {
    endpoint.client(http) // overlap: authentication error (Parent)|business error #1 (Child)
    endpoint.server(auth) { _ -> Status.NoContent } // overlap: authentication error (Parent)|business error #1 (Child)
}

private fun <A, B> generic(first: Output<A>, second: Output<B>) =
    Endpoint.get("generic").errors(first).errors(second).returns(Status.NoContent)
private fun <A, B> genericSecured(first: Output<A>, second: Output<B>) =
    Endpoint.secured(Security.bearer()).errors(first).get("generic-secured").errors(second).returns(Status.NoContent)
private val later = generic(payload<Unit>(Status.NotFound), payload<Alias>(Status.Gone)) // overlap: business error #1 (Unit)|business error #2 (Unit)
private val laterAuth = genericSecured(payload<Parent>(Status.Unauthorized), payload<Child>(Status.NotFound)) // overlap: authentication error (Parent)|business error #1 (Child)
private val laterValid = generic(payload<Child>(Status.NotFound), payload<Sibling>(Status.Gone))

// Binding a value supplied by code compiled without the plugin checks its substituted receiver.
private fun bindings(endpoint: DirectPublic2<InputAbsent, Unit, Parent, Child, Status.NoContent>, http: HttpClient) {
    endpoint.client(http) // overlap: business error #1 (Parent)|business error #2 (Child)
    endpoint.server { Status.NoContent } // overlap: business error #1 (Parent)|business error #2 (Child)
}

// This remains a known limitation: unrelated interfaces may have a common implementation.
private val sharedImplementation = generic(payload<Left>(Status.NotFound), payload<Right>(Status.Gone))
