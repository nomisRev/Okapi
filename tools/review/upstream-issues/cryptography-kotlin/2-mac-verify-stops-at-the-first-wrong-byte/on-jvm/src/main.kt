import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.providers.jdk.JDK

fun main() {
    println("Java ${System.getProperty("java.version")}, ${System.getProperty("os.arch")}")
    measure("JDK", CryptographyProvider.JDK)
}
