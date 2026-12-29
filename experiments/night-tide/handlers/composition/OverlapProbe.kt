package probe

import http.*

private typealias Alias = Unit
private sealed interface Parent
private object Child : Parent
private object Sibling : Parent
private interface Left
private interface Right
private object Both : Left, Right
private class Box<T>
private class Out<out T>

private fun <T> payload(status: Status): Output<T> = case(status).transform({ error("compile only") }, {})
private val secured = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized)
private val unit = Endpoint.secured(Security.bearer()).errors(case(Status.Unauthorized))

private fun valid() {
    secured.get("one").returns(Status.NoContent)
    secured.get("two").errors(Status.NotFound).returns(Status.NoContent)
    secured.get("three").errors(Status.NotFound, Status.Conflict).returns(Status.NoContent)
    secured.get("siblings").errors(payload<Child>(Status.NotFound), payload<Sibling>(Status.Gone)).returns(Status.NoContent)
    secured.get("boxes").errors(payload<Box<Child>>(Status.NotFound), payload<Box<Parent>>(Status.Gone)).returns(Status.NoContent)
    secured.get("lists").errors(payload<List<String>>(Status.NotFound), payload<List<Int>>(Status.Gone)).returns(Status.NoContent)
}

private fun ambiguous() {
    unit.get("units").errors(case(Status.NotFound)).returns(Status.NoContent) // overlap
    unit.get("alias").errors(payload<Alias>(Status.NotFound)).returns(Status.NoContent) // overlap
    unit.get("hidden").errors(Status.NotFound).errors(case(Status.Gone)).returns(Status.NoContent) // overlap
    Endpoint.get("mixed").errors(case(Status.Conflict)).errors(Status.NotFound).errors(case(Status.Gone)).returns(Status.NoContent) // overlap
    secured.get("pair").errors(case(Status.NotFound), case(Status.Gone)).returns(Status.NoContent) // overlap
    secured.get("parent").errors(payload<Parent>(Status.NotFound), payload<Child>(Status.Gone)).returns(Status.NoContent) // overlap
    secured.get("reverse").errors(payload<Child>(Status.NotFound), payload<Parent>(Status.Gone)).returns(Status.NoContent) // overlap
    secured.get("covariant").errors(payload<Out<Child>>(Status.NotFound), payload<Out<Parent>>(Status.Gone)).returns(Status.NoContent) // overlap
    secured.get("star").errors(payload<Box<*>>(Status.NotFound), payload<Box<Child>>(Status.Gone)).returns(Status.NoContent) // overlap
    secured.get("nullable").errors(payload<String?>(Status.NotFound), payload<String>(Status.Gone)).returns(Status.NoContent) // overlap
    secured.get("wide").errors(payload<Status>(Status.Gone)).returns(Status.NoContent) // overlap
}

// These types may share a value without either being a subtype of the other.
private fun gaps() {
    secured.get("null").errors(payload<Int?>(Status.NotFound), payload<String?>(Status.Gone)).returns(Status.NoContent)
    secured.get("both").errors(payload<Left>(Status.NotFound), payload<Right>(Status.Gone)).returns(Status.NoContent)
}

// The declaration is generic. The substitution can merge the types later.
private fun <A, B> generic(first: Output<A>, second: Output<B>) =
    secured.get("generic").errors(first).errors(second).returns(Status.NoContent)

private val later = generic(case(Status.NotFound), case(Status.Gone))
