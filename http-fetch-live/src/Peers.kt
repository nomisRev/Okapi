@file:OptIn(ExperimentalWasmJsInterop::class)
@file:JsModule("./peer.mjs")

import kotlin.js.Promise

internal external fun exit(code: Int)
internal external fun closePeer(server: JsAny)
internal external fun mark(server: JsAny)
internal external fun marked(): Int

// What the client trusts, for the tests of TLS. Node's `fetch` trusts the CAs of the process, so they are changed for a test
// and back; Deno's takes a client of its own, which trusts the CA of the tests besides the system's.
internal external fun trustOnNode(ca: String?): Unit

/**
 * A `fetch` over `node:http2`, for the tests: Node's own speaks HTTP/1.1 only. One session to [origin], which trusts the CA of the tests;
 * it fails a request when the server does not speak HTTP/2. It is full duplex: the response is handed over while the request is sent.
 */
internal external fun http2Fetch(origin: String, ca: String): JsAny

/** Writes [bytes], one byte for each character, to a connection to [port], and reads until the server closes it, one character for each byte. */
internal external fun rawBytes(port: Int, bytes: String): Promise<JsString>

/** Writes [text] to a connection to [port], and reads until the server closes it. */
internal external fun raw(port: Int, text: String): Promise<JsString>

/** Writes [first] to a connection to [port], and [second] [gap] milliseconds later, and reads until the server closes it. */
internal external fun rawTwice(port: Int, first: String, second: String, gap: Int): Promise<JsString>

/** A form of the runtime: its content type, a line feed, and its body with one character for each byte. */
internal external fun formOfTheRuntime(title: String): Promise<JsString>

/** What the runtime reads in a form of [type], whose [bytes] are one character each. A file is its name, its type and its bytes. */
internal external fun readByTheRuntime(type: String, bytes: String): Promise<JsString>

internal external fun checkFiles(port: Int): Promise<JsAny?>

// Use Node's WebSocket client for HTTP/1.1 and raw bytes on node:http2 as the other peer.
internal external fun exercise(port: Int, secure: Int, ca: String): Promise<JsAny?>

// Leave the response body open. The client must release the refused exchange on the head alone.
internal external fun refusingPeer(http2: Boolean): Promise<JsAny>

internal external fun rawServer(enabled: Boolean): Promise<JsAny>
