package http.config

import http.Port
import http.originOrNull
import io.github.nomisrev.config.Decoder

val port = Decoder("port in 1..65535") { it.toIntOrNull()?.takeIf(Port::valid)?.let(::Port) }
val origin = Decoder("HTTP origin", ::originOrNull)
