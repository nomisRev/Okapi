        right("scoped decoding recovers a stream while forwarding authentication and the other error") {
            """
            val endpoint = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized).get("scoped")
                .errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<Int>())).returns(Status.NoContent)
            context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>)
            suspend fun run(http: HttpClient): Int = endpoint.exchange(http) { response ->
                arrow.core.raise.recover({ response.decode(); 0 }) { problems: Flow<Int> -> problems.toList().size }
            }
            """
        }
        wrong("scoped decoding still requires the stream error context", "no context argument") {
            """
            val endpoint = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized).get("scoped")
                .errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<Int>())).returns(Status.NoContent)
            context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>)
            suspend fun run(http: HttpClient) = endpoint.exchange(http) { response -> response.decode() }
            """
        }
        wrong("scoped decoding still requires authentication even when business errors are handled", "no context argument") {
            """
            val endpoint = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized).get("scoped")
                .errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<Int>())).returns(Status.NoContent)
            context(_: Raise<Status.NotFound>, _: Raise<Flow<Int>>)
            suspend fun run(http: HttpClient) = endpoint.exchange(http) { response -> response.decode() }
            """
        }
        right("an exchange can leave the response unread without requiring Raise contexts") {
            """
            val endpoint = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized).get("scoped")
                .errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<Int>())).returns(Status.NoContent)
            suspend fun run(http: HttpClient): Int = endpoint.exchange(http) { 0 }
            """
        }
