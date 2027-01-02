import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.ECDSA
import dev.whyoleg.cryptography.providers.jdk.JDK

fun main() {
    println("Java ${System.getProperty("java.version")}")
    verifyCutSignature("JDK", CryptographyProvider.JDK, ECDSA.SignatureFormat.RAW)
    verifyCutSignature("JDK", CryptographyProvider.JDK, ECDSA.SignatureFormat.DER)
}
