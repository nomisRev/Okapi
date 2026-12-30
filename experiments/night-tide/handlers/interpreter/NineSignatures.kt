package tickets

import arrow.core.raise.Raise
import http.*

fun nineSignatures(public: NineBookingsPublicClient, bound: NineBookingsClient) {
    val input: suspend context(
        Raise<Status.BadRequest>, Raise<Status.NotFound>, Raise<Status.Conflict>,
        Raise<Status.Gone>, Raise<Status.PreconditionFailed>, Raise<Status.TooManyRequests>,
        Raise<Status.InternalServerError>, Raise<Status.ServiceUnavailable>, Raise<Status.GatewayTimeout>,
    ) (Int) -> Status.NoContent = public.check
    val noInput: suspend context(
        Raise<Status.BadRequest>, Raise<Status.NotFound>, Raise<Status.Conflict>,
        Raise<Status.Gone>, Raise<Status.PreconditionFailed>, Raise<Status.TooManyRequests>,
        Raise<Status.InternalServerError>, Raise<Status.ServiceUnavailable>, Raise<Status.GatewayTimeout>,
    ) () -> Status.NoContent = public.current
    val secured: suspend context(
        Raise<Status.Unauthorized>, Raise<Status.BadRequest>, Raise<Status.NotFound>, Raise<Status.Conflict>,
        Raise<Status.Gone>, Raise<Status.PreconditionFailed>, Raise<Status.TooManyRequests>,
        Raise<Status.InternalServerError>, Raise<Status.ServiceUnavailable>, Raise<Status.GatewayTimeout>,
    ) (Int) -> Status.NoContent = bound.secure
    val securedNoInput: suspend context(
        Raise<Status.Unauthorized>, Raise<Status.BadRequest>, Raise<Status.NotFound>, Raise<Status.Conflict>,
        Raise<Status.Gone>, Raise<Status.PreconditionFailed>, Raise<Status.TooManyRequests>,
        Raise<Status.InternalServerError>, Raise<Status.ServiceUnavailable>, Raise<Status.GatewayTimeout>,
    ) () -> Status.NoContent = bound.secureCurrent
}
