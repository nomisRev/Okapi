package http.wasi.crypto

import bindings.crypto.Operations

/** Install the composed backend once, before the application creates a verifier. */
fun installWasiCrypto(): WasiCrypto = WasiCrypto(
    Operations::sha256, Operations::validP256Key, Operations::verifyEs256,
    Operations::validRsaKey, Operations::verifyRs256,
).install()
