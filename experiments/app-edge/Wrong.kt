package example

import arrow.core.raise.Raise
import arrow.fx.coroutines.ResourceScope
import http.HttpClient
import http.Port
import http.invoke
import http.netty.nettyServer

// Wrong uses, and what Kotlin 2.5.0 says. `run.py` checks that each line after `// refused` is an error, and that the one after `// accepted` is not.

// refused: No context argument for 'http: HttpClient' found.
suspend fun noClient() = health()

// refused: No context argument for 'raise: Raise<E>' found.
context(_: HttpClient) suspend fun noRaise() = UserApi.get(1)

// refused: Multiple potential context arguments for 'http: HttpClient' in scope.
context(github: HttpClient, issuer: HttpClient) suspend fun twoClients() = health()

// refused: No context argument for 'raise: Raise<E>' found.
context(_: HttpClient, _: Raise<String>) suspend fun otherError() = UserApi.get(1)

// refused: This response has a stream, and a stream is read in a block, before the call is over. Said by the checker of `http-checker`.
context(_: HttpClient) suspend fun noBlock() = UserApi.export()

// accepted: an engine takes its `ResourceScope` from the context, so a function with the scope in its context starts one.
context(_: ResourceScope) suspend fun fromContext() = nettyServer({ TODO() }, Port(8080))
