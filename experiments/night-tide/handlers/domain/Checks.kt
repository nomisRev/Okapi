package checks

import http.*
import tickets.*

private val typed: Case<Status.NoContent> = case(Status.NoContent)
private val described: Case<Missing> = case(Status.NotFound, fixed(Missing)).description("Missing")
private val fixedCase: Case<Missing> = case(Status.NotFound, fixed(Missing))
private val payload: Case<Refusal> = case(Status.Conflict, json<Refusal>())
private val inferred: Case<Refusal> = case(Status.Conflict, json())
private val query = case(Status.BadRequest, Query.int("page")) // query
private val shortcut = noContent() // shortcut
private val hidden = empty(Status.NoContent) // empty
private val rejected = case(Status.Conflict, json<BookingError.Rejected>())
private val discardHeader = Cases.BookingError(
    unknownHold = case(Status.NotFound, Header.string("ETag")), // header
    rejected = rejected,
)
private val discardBody = Cases.BookingError(
    unknownHold = case(Status.NotFound, json<Refusal>()), // body
    rejected = rejected,
)
private val statusFromHeader = case(Status.NotFound, Header.string("X-Hold"))
    .transform({ Status.NotFound }, { "missing" })
private val wrong = Cases.BookingError(
    unknownHold = statusFromHeader, // generated
    rejected = rejected,
)
private val onlyUnknown = Endpoint.get("unknown").returns(case(Status.Ok, fixed(BookingError.UnknownHold)))
private val wrongBranch = onlyUnknown.server { BookingError.Rejected(1) } // sibling
private val invalid = Bookings.release.server { Missing } // result

private val positional: Case<Missing> = case(Status.NotFound, Missing) // object
private val accidentalText: Case<String> = case(Status.BadRequest, "wrong input") // string
private val accidentalCase = case(Status.Gone, case(Status.NotFound)) // nested
private val accidentalQuery = case(Status.BadRequest, value = Query.int("page")) // named
