package probe

import http.*

@OptIn(CustomStatusCode::class)
private object Quota : Status(460, "Quota")
@OptIn(CustomStatusCode::class)
private object NoPayload : Status(204)
@OptIn(CustomStatusCode::class)
private class Variable(code: Int) : Status(code)
private typealias Limit = Quota

private fun constantHeader() = Header.string("X-Info")

private fun valid() {
    val quota: Limit = Quota
    attempt(Quota) { Unit }
    Endpoint.get("a").errors(Status.NotFound)
    Endpoint.get("b").errors(quota)
    Endpoint.get("c").errors(case(Status(460)))
    Endpoint.get("d").errors(case(Status.BadRequest, text()))
    Endpoint.get("e").returns(Status.NoContent)
    case(Status.Ok, text())
    case(Status(200, "No Content"), text())
    case(Status(460, "Not Modified"), text())
    case(Status(204), constantHeader())

    case(Status(200), text())
    case(Quota, text())
    Endpoint.get("quota").errors(Quota, Status.NotFound, Status.Conflict)
    Endpoint.get("raw").errors(case(Variable(460)))
    case(Status.NoContent)
    Endpoint.secured(Security.bearer()).errors(Status.Unauthorized)
        .post("f").errors(Status.NotFound, Quota)
}

private fun invalid(raw: Status, condition: Boolean) {
    attempt(raw) { Unit } // exact
    attempt(Variable(460)) { Unit } // exact
    Endpoint.get("a").errors(raw) // exact
    Endpoint.get("b").errors(Status(460)) // exact
    Endpoint.get("c").errors(Variable(460)) // exact
    Endpoint.get("d").errors<Status>(Status.NotFound) // exact
    Endpoint.get("e").errors(if (condition) Status.NotFound else Quota) // exact
    Endpoint.secured(Security.bearer()).errors(raw) // exact
    val api = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized)
    api.post("f").errors(raw) // exact
    api.post("g").errors(raw, Quota) // exact
    api.post("h").errors(second = raw, first = Quota) // exact
    Endpoint.get("public").errors(raw, Quota) // exact
    Endpoint.get("three").errors(Quota, Status.NotFound, Variable(456)) // exact
    api.post("three").errors(Status.Gone, raw, Status.NotFound) // exact
    case(Status.NoContent, text()) // body
    case(Status.ResetContent, text()) // body
    case(Status.NotModified, text()) // body
    case(Status.UploadResumptionSupported, text()) // body
    case(Status(204), text()) // body
    case(Status(199, "Informational"), text()) // body
    case(NoPayload, text()) // body
}
