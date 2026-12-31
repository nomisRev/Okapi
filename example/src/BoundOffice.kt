package example.bound

import http.*

val officeSecurity = Security.bearer()

class Holds : Group() {
    val release by Endpoint.secured(officeSecurity).errors(Status.Unauthorized)
        .delete { "holds" / int("id") }
        .errors(Status.NotFound).errors(Status.Conflict).returns(Status.NoContent)
}

/** One description generates public and authenticated views without repeating its error types. */
object Office : Group() {
    val health by Endpoint.get("health").returns(Status.NoContent)
    val explicitUnit by Endpoint.post("unit").parameters { fixed(Unit) }.returns(Status.NoContent)
    val account by Endpoint.secured(officeSecurity).errors(Status.Unauthorized)
        .get("account").returns(ok(text()))
    val holds by Holds()
    val validate by Endpoint.secured(officeSecurity).errors(Status.Unauthorized)
        .post { "documents" / int("id") / "validate" }
        .errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<Int>()))
        .returns(Status.NoContent)
    val versioned by Endpoint.get { "versioned" / int("id") }
        .errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<Int>()))
        .returns(Status.NoContent).given(Header.int("Version"))
    val unitVersion by Endpoint.get("unit-version").parameters { fixed(Unit) }
        .returns(Status.NoContent).given(Header.int("Version"))
    val events by Endpoint.get("events").returns(ok(json.lines<Int>()))
}

/** Different schemes of the same credential type are a runtime construction error. */
class IndependentSchemes : Group() {
    val first by Endpoint.secured(Security.bearer()).errors(Status.Unauthorized)
        .get("first").returns(Status.NoContent)
    val second by Endpoint.secured(Security.apiKey(Header.string("Key"))).errors(Status.Unauthorized)
        .get("second").returns(Status.NoContent)
}
