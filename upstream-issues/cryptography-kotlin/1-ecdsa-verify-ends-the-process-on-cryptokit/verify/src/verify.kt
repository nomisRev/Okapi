import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDSA
import dev.whyoleg.cryptography.algorithms.SHA256

/** Verifies a signature of the provider's own, and then the same signature without its last byte. */
fun verifyCutSignature(name: String, provider: CryptographyProvider, format: ECDSA.SignatureFormat) {
    val data = "data".encodeToByteArray()
    val keys = provider.get(ECDSA).keyPairGenerator(EC.Curve.P256).generateKeyBlocking()
    val signature = keys.privateKey.signatureGenerator(SHA256, format).generateSignatureBlocking(data)
    val verifier = keys.publicKey.signatureVerifier(SHA256, format)

    println("$name, $format, its own signature of ${signature.size} bytes: " + verifier.tryVerifySignatureBlocking(data, signature))

    val cut = signature.copyOf(signature.size - 1)
    println("$name, $format, the same signature without its last byte: " + runCatching { verifier.tryVerifySignatureBlocking(data, cut) })
}
