import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.ECDSA
import dev.whyoleg.cryptography.providers.apple.Apple
import dev.whyoleg.cryptography.providers.cryptokit.CryptoKit

// Run with no argument for ECDSA.SignatureFormat.RAW, and with `der` for ECDSA.SignatureFormat.DER.
fun main(args: Array<String>) {
    val format = if ("der" in args) ECDSA.SignatureFormat.DER else ECDSA.SignatureFormat.RAW

    verifyCutSignature("Apple", CryptographyProvider.Apple, format)
    verifyCutSignature("CryptoKit", CryptographyProvider.CryptoKit, format)

    println("The end of main.") // Not printed: the process ends in the call above with the CryptoKit provider.
}
