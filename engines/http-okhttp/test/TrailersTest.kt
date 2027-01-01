package http.okhttp

import http.HttpClient
import http.HttpHandler
import http.engine.TrailersContract
import kotlin.coroutines.CoroutineContext

class OkHttpTrailersTest : TrailersContract() {
    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A =
        OkHttpEngineTest().served(handler, context, block)
}

class OkHttpHttp2TrailersTest : TrailersContract() {
    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A =
        OkHttpHttp2Test().served(handler, context, block)
}
