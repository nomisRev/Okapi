package http.netty

import http.HttpClient
import http.HttpHandler
import http.engine.TrailersContract
import kotlin.coroutines.CoroutineContext

class NettyTrailersTest : TrailersContract() {
    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A =
        NettyEngineTest().served(handler, context, block)
}

class NettyHttp2TrailersTest : TrailersContract() {
    // Netty's HttpConversionUtil removes the announcement when decoding HTTP/2 headers.
    override val exposesAnnouncement = false
    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A =
        NettyClientHttp2Test().served(handler, context, block)
}

class NettyH2cTrailersTest : TrailersContract() {
    override val exposesAnnouncement = false
    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A =
        NettyClientH2cTest().served(handler, context, block)
}
