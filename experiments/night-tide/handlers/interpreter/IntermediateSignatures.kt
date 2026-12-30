package tickets

import arrow.core.raise.Raise
import http.*

fun intermediateSignatures(public: IntermediateBookingsPublicClient, bound: IntermediateBookingsClient) {
    val check4: suspend context(Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>) (Int) -> Status.NoContent = public.check4
    val current4: suspend context(Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>) () -> Status.NoContent = public.current4
    val secure4: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>) (Int) -> Status.NoContent = bound.secure4
    val secureCurrent4: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>) () -> Status.NoContent = bound.secureCurrent4
    val check5: suspend context(Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>) (Int) -> Status.NoContent = public.check5
    val current5: suspend context(Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>) () -> Status.NoContent = public.current5
    val secure5: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>) (Int) -> Status.NoContent = bound.secure5
    val secureCurrent5: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>) () -> Status.NoContent = bound.secureCurrent5
    val check6: suspend context(Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>, Raise<Status.InternalServerError>) (Int) -> Status.NoContent = public.check6
    val current6: suspend context(Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>, Raise<Status.InternalServerError>) () -> Status.NoContent = public.current6
    val secure6: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>, Raise<Status.InternalServerError>) (Int) -> Status.NoContent = bound.secure6
    val secureCurrent6: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>, Raise<Status.InternalServerError>) () -> Status.NoContent = bound.secureCurrent6
    val check7: suspend context(Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>, Raise<Status.InternalServerError>, Raise<Status.ServiceUnavailable>) (Int) -> Status.NoContent = public.check7
    val current7: suspend context(Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>, Raise<Status.InternalServerError>, Raise<Status.ServiceUnavailable>) () -> Status.NoContent = public.current7
    val secure7: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>, Raise<Status.InternalServerError>, Raise<Status.ServiceUnavailable>) (Int) -> Status.NoContent = bound.secure7
    val secureCurrent7: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>, Raise<Status.InternalServerError>, Raise<Status.ServiceUnavailable>) () -> Status.NoContent = bound.secureCurrent7
    val check8: suspend context(Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>, Raise<Status.InternalServerError>, Raise<Status.ServiceUnavailable>, Raise<Status.GatewayTimeout>) (Int) -> Status.NoContent = public.check8
    val current8: suspend context(Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>, Raise<Status.InternalServerError>, Raise<Status.ServiceUnavailable>, Raise<Status.GatewayTimeout>) () -> Status.NoContent = public.current8
    val secure8: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>, Raise<Status.InternalServerError>, Raise<Status.ServiceUnavailable>, Raise<Status.GatewayTimeout>) (Int) -> Status.NoContent = bound.secure8
    val secureCurrent8: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>, Raise<Status.TooManyRequests>, Raise<Status.InternalServerError>, Raise<Status.ServiceUnavailable>, Raise<Status.GatewayTimeout>) () -> Status.NoContent = bound.secureCurrent8
}
