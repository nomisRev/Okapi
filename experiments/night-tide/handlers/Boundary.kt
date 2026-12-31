package checks

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import http.*
import tickets.*

private suspend fun Raise<Missing>.local(subject: String, key: Int) { if (key == 0) raise(Missing) }

private fun common(
    buyers: Authentication<OfficeToken, String, Unauthorized>,
    client: OfficeClient,
    wrongKey: Authentication<String, String, Unauthorized>,
    wrongError: Authentication<OfficeToken, String, Missing>,
) {
    Office.holds.release.server(buyers) { _, _ -> raise(Expired) } // undeclared
    Office.holds.release.server(buyers) { _, _ -> raise(Status.BadRequest) } // arbitrary
    Office.holds.release.server(buyers) { _, _ -> raise("denied") } // string
    Office.holds.release.server(wrongKey) { _, _ -> } // credential
    Office.holds.release.server(wrongError) { _, _ -> } // verifier
    Office.holds.release.server(buyers) { _: Int, _: Int -> } // principal
    Office.holds.release.server(buyers) { _: String, _: Boolean -> } // input
    Office.holds.release.server(buyers) { _, key -> client.holds.confirm(key) } // extra error
    Office.holds.release.server(buyers) { _, _ -> raise(Unauthorized) } // direct
    Office.holds.release.server(buyers) { _, key -> client.holds.release(key) } // upstream
    Office.holds.release.server(buyers, Raise<Missing>::local) // reference
    Office.holds.release.server(buyers) { _, _ -> raise(Missing) } // declared
    Office.account.server(buyers) { _ -> raise(Missing) } // Nothing
    Office.holds.release.server(buyers) { _, _ -> raise(Unit) } // unit
    Office.holds.release.server(buyers) { _, _ -> Status.Conflict } // discarded
    Office.account.server(buyers) { _ -> Account(null) } // no input
}
