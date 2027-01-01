package impl

import http.*
import io.github.nomisrev.jwt.checkEs256
import io.github.nomisrev.jwt.checkRs256

internal val cryptoChecks = Endpoint(Method.GET, "check-crypto", ok(text())).server {
    checkProvider(provider)
    checkEs256()
    checkRs256()
    "ok"
}
