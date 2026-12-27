package impl

import http.*
import io.github.nomisrev.jwt.checkEs256

internal val cryptoChecks = Endpoint(Method.GET, "check-crypto", ok(text())).server {
    checkProvider(provider)
    checkEs256()
    "ok"
}
