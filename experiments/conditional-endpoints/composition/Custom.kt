package comparison

import arrow.core.raise.Raise
import arrow.core.raise.recover
import http.*
import http.cache.*
import http.cache.experiment.*

private val metadata = cacheMetadata()
val replies = Cases.ReadReply(
    fresh = ok(Parts.ReadReply.Fresh(
        value = json(), language = Header.string("Content-Language"), metadata = metadata,
    )).description("Catalogue in the selected language"),
    same = case(Status.NotModified, Parts.ReadReply.Same(metadata)),
)

val readErrors = Cases.ReadError(
    missing = case(Status.NotFound),
    unacceptable = case(Status.NotAcceptable),
    changed = case(Status.PreconditionFailed,
        Parts.ReadError.Changed(revision = Header.string("X-Current-Revision"))),
)

val custom = Endpoint(Method.GET, path, replies, readErrors) { shop ->
    withConditions(Parts.Selection(shop = shop, language = language))
}.documented(id = "catalogue")

fun customRoute(store: Store) = custom.responding(ReadError.Unacceptable) { input, respond: Responder<Catalogue> ->
    val errors = this
    recover({
        store.transaction(input) { view ->
            when (val result = respond(view.etag, lifetime, vary) { view.render() }) {
                is Conditional.Found -> ReadReply.Fresh(
                    result.value, if (input.language == "fr") "fr" else "en", result.metadata,
                )
                is Conditional.NotModified -> ReadReply.Same(result.metadata)
                Conditional.PreconditionFailed -> errors.raise(ReadError.Changed(view.etag.revision))
            }
        }
    }) { failure: Failure ->
        raise(when (failure) {
            Failure.Missing -> ReadError.Missing
            Failure.Unacceptable -> ReadError.Unacceptable
        })
    }
}

fun readCatalogue(client: HttpClient): suspend Raise<ReadError>.(Selection) -> Catalogue {
    val send = custom.client(client)
    return { input ->
        when (val response = send(ReadRequest(input))) {
            is ReadReply.Fresh -> response.value
            is ReadReply.Same -> throw UnexpectedStatus(Status.NotModified)
        }
    }
}
