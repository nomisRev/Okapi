package http.app

import http.Port
import http.Server
import http.fetch.fetchClient
import http.fetch.nodeServer

/** A Node listener and the runtime's Fetch client. Pass null for a free port. */
fun node(port: Port? = null, host: String = "127.0.0.1"): Engine<Server> =
    Engine(client = { fetchClient() }) { handler, _ -> nodeServer(handler, port, host) }
