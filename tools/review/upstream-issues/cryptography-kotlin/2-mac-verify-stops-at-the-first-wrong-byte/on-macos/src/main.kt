import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.providers.apple.Apple
import dev.whyoleg.cryptography.providers.cryptokit.CryptoKit

fun main() {
    measure("Apple", CryptographyProvider.Apple)
    measure("CryptoKit", CryptographyProvider.CryptoKit)
}
