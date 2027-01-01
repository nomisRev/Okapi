import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.HMAC
import dev.whyoleg.cryptography.algorithms.SHA512
import kotlin.time.TimeSource

/**
 * How long `tryVerifySignature` of an HMAC takes for a tag that is wrong in its first byte, and for one that is wrong
 * only in its last byte. A third tag, also wrong in its first byte, shows how much two equal cases differ by chance.
 */
fun measure(name: String, provider: CryptographyProvider, rounds: Int = 400, calls: Int = 20_000) {
    val data = ByteArray(16) { it.toByte() }
    val key = provider.get(HMAC).keyDecoder(SHA512).decodeFromByteArrayBlocking(HMAC.Key.Format.RAW, ByteArray(64) { (it * 7).toByte() })
    val tag = key.signatureGenerator().generateSignatureBlocking(data)
    val verifier = key.signatureVerifier()
    check(verifier.tryVerifySignatureBlocking(data, tag))

    fun wrongAt(index: Int, bit: Int) = tag.copyOf().also { it[index] = (it[index].toInt() xor bit).toByte() }
    val first = wrongAt(0, bit = 1)
    val control = wrongAt(0, bit = 2)
    val last = wrongAt(tag.size - 1, bit = 1)

    fun batch(candidate: ByteArray): Double {
        val start = TimeSource.Monotonic.markNow()
        repeat(calls) { check(!verifier.tryVerifySignatureBlocking(data, candidate)) }
        return start.elapsedNow().inWholeNanoseconds.toDouble() / calls
    }
    repeat(50) { batch(first); batch(last); batch(control) } // warm up

    val firsts = DoubleArray(rounds)
    val controls = DoubleArray(rounds)
    val lasts = DoubleArray(rounds)
    repeat(rounds) { round ->
        // The order changes every round, so that a drift favours none of the three.
        when (round % 3) {
            0 -> { firsts[round] = batch(first); lasts[round] = batch(last); controls[round] = batch(control) }
            1 -> { lasts[round] = batch(last); controls[round] = batch(control); firsts[round] = batch(first) }
            else -> { controls[round] = batch(control); firsts[round] = batch(first); lasts[round] = batch(last) }
        }
    }

    fun DoubleArray.median() = sorted()[size / 2]
    fun Double.rounded() = (this * 100).toLong() / 100.0
    println("$name, HMAC-SHA512, a tag of ${tag.size} bytes, median of $rounds rounds of $calls calls, in ns per call:")
    println("  wrong in the first byte            ${firsts.median().rounded()}")
    println("  wrong in the first byte, control   ${controls.median().rounded()}")
    println("  wrong in the last byte             ${lasts.median().rounded()}")
    println("  last - first                       ${(lasts.median() - firsts.median()).rounded()}")
    println("  control - first                    ${(controls.median() - firsts.median()).rounded()}")
}
