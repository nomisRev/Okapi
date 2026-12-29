package checks

import http.*
import tickets.*

private val typed: Case<Status.NoContent> = case(Status.NoContent)
private val described: Case<Missing> = case(Status.NotFound).description("Missing").asValue(Missing)
private val fixedCase: Case<Missing> = case(Status.NotFound, fixed(Missing))
private val payload: Case<Refusal> = case(Status.Conflict, json<Refusal>())
private val inferred: Case<Refusal> = case(Status.Conflict, json())
private val query = case(Status.BadRequest, Query.int("page")) // query
private val shortcut = noContent() // shortcut
private val hidden = empty(Status.NoContent) // empty
private val discardHeader = case(Status.NoContent, Header.string("ETag")).asValue(Released) // header
private val discardBody = case(Status.Conflict, json<Refusal>()).asValue(Expired) // body
private val mappedTwice = case(Status.NotFound).asValue(Missing).asValue(Expired) // twice
private val wrong = Cases.BookingError(
    unknownHold = case(Status.NotFound, text()), // generated
    rejected = case(Status.Conflict, json<BookingError.Rejected>()),
)
private val invalid = Bookings.release.server { Missing } // result

private val positional: Case<Missing> = case(Status.NotFound, Missing) // object
private val accidentalText: Case<String> = case(Status.BadRequest, "wrong input") // string
private val accidentalCase = case(Status.Gone, case(Status.NotFound)) // nested
private val accidentalQuery = case(Status.BadRequest, value = Query.int("page")) // named
