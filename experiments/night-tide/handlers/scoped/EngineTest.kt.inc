    @Test
    fun `scoped recovery reads an authenticated error stream before its producer finishes`() = live {
        val bearer = Security.bearer()
        val endpoint = Endpoint.secured(bearer).errors(Status.Unauthorized)
            .get { "scoped" / int("id") }
            .errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<Int>()))
            .returns(Status.NoContent)
        val authentication = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { token: String ->
            if (token != "Ada") raise(Status.Unauthorized)
            token
        }
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        val server = routes(endpoint.server(authentication) { _, id ->
            if (id == 0) raise(Status.NotFound)
            if (id == 2) raise(flow { emit(10); kotlinx.coroutines.yield(); emit(20); finish.await(); emit(30) })
            Status.NoContent
        })
        served(server) { http ->
            suspend fun call(token: String, id: Int): List<Int> = endpoint.exchange(http.with(bearer) { token }, id) { response ->
                recover({ recover({ recover({ response.decode(); [204] }) { _: Status.NotFound -> [404] } }) {
                    _: Status.Unauthorized -> [401]
                } }) { problems: kotlinx.coroutines.flow.Flow<Int> ->
                    // This must complete while the producer is still waiting for EOF permission.
                    assertTrue(!finish.isCompleted)
                    val first = problems.take(2).toList()
                    assertTrue(!finish.isCompleted)
                    first
                }
            }
            try {
                assertEquals([204], call("Ada", 1))
                assertEquals([404], call("Ada", 0))
                assertEquals([401], call("wrong", 2))
                assertEquals([10, 20], call("Ada", 2))
            } finally { finish.complete(Unit) }
        }
    }
