package invitations

import http.app.*

val reversed = invitationApi then storage
val wrongInput = application(adminPort, api) { port, routes -> http.routes(routes(port)) }
val mismatch = invitationApi + (storage then reminders)
