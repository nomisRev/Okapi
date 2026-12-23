package http.oauth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A login that a device without a browser started (RFC 8628, 3.2): the user opens [verificationUri] on a phone or a computer and types
 * [userCode], or opens [verificationUriComplete], which has the code in it and fits a QR code. Meanwhile the device waits:
 * [OAuthClient.deviceTokens].
 *
 * [expiresIn] is for how many seconds the codes hold, and [interval] how many seconds the device waits between two questions.
 * [deviceCode] is the secret of the device, and the text of this shows none of it.
 */
@Serializable
data class DeviceAuthorization(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val verificationUriComplete: String? = null,
    val expiresIn: Long,
    val interval: Long = 5,
) {
    override fun toString(): String = "DeviceAuthorization(userCode=$userCode, verificationUri=$verificationUri, expiresIn=$expiresIn, interval=$interval)"
}

/** As an issuer answers it. Google says `verification_url`, from before the standard. */
@Serializable
internal class DeviceAnswer(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_uri") val verificationUri: String? = null,
    @SerialName("verification_url") val verificationUrl: String? = null,
    @SerialName("verification_uri_complete") val verificationUriComplete: String? = null,
    @SerialName("expires_in") @Serializable(with = LenientSeconds::class) val expiresIn: Long,
    @Serializable(with = LenientSeconds::class) val interval: Long = 5,
)
