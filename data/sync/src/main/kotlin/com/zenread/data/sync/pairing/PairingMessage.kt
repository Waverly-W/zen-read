package com.zenread.data.sync.pairing

import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What scanning a QR code gave. */
sealed interface PairingScan {
    /** Shown by the web client at [origin]: a session on its relay and the page's one-time public key. */
    class Code internal constructor(val origin: String, internal val session: String, internal val publicKey: ByteArray) : PairingScan

    /** From a web client that speaks a later version of the protocol. */
    data object NewerVersion : PairingScan

    /** Some other QR code. */
    data object Unknown : PairingScan
}

/** Reads the text of a QR code; only codes of the web client at [origin] count. */
internal fun parsePairingCode(text: String, origin: String): PairingScan {
    val rest = text.trim().takeIf { it.startsWith("$origin/app/#/pair/") }?.removePrefix("$origin/app/#/pair/") ?: return PairingScan.Unknown
    val match = CODE.matchEntire(rest)
        ?: return if (VERSION.containsMatchIn(rest) && !rest.startsWith("1.")) PairingScan.NewerVersion else PairingScan.Unknown
    val (session, key) = match.destructured
    val publicKey = runCatching { Base64.getUrlDecoder().decode(key) }.getOrNull()
    return if (publicKey?.size == POINT_SIZE && publicKey[0] == UNCOMPRESSED) PairingScan.Code(origin, session, publicKey) else PairingScan.Unknown
}

@Serializable
internal class PairingPayload(val url: String, val folder: String, val username: String, val password: String)

@Serializable
private class PairingEnvelope(val v: Int, val key: String, val iv: String, val data: String)

/**
 * Seals the account for the page that showed [code], version 1. The same rules in TypeScript:
 * `web/src/pairing/message.ts`; both are tested against `web/test/fixtures/pairing/v1.json`.
 *
 * ECDH on P-256 between the page's key and a new one of ours, HKDF-SHA256 over both public keys
 * with the session as salt, then AES-256-GCM. Only the page can open the result.
 */
@Throws(GeneralSecurityException::class)
internal fun sealPairingMessage(
    code: PairingScan.Code,
    payload: PairingPayload,
    keys: KeyPair = newKeyPair(),
    iv: ByteArray = ByteArray(IV_SIZE).also(SecureRandom()::nextBytes),
): String {
    val own = keys.public as ECPublicKey
    val point = ECPoint(BigInteger(1, code.publicKey.copyOfRange(1, 33)), BigInteger(1, code.publicKey.copyOfRange(33, POINT_SIZE)))
    val page = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, own.params))
    val shared = KeyAgreement.getInstance("ECDH").run {
        init(keys.private)
        doPhase(page, true)
        generateSecret()
    }
    val ownPoint = byteArrayOf(UNCOMPRESSED) + own.w.affineX.toFixedBytes() + own.w.affineY.toFixedBytes()
    val session = code.session.toByteArray()
    // HKDF with one block of output, which is exactly the key.
    val key = hmac(hmac(session, shared), LABEL.toByteArray() + code.publicKey + ownPoint + byteArrayOf(1))
    val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        updateAAD(session)
    }
    val plain = Json.encodeToString(payload).toByteArray()
    // Padded with spaces, so that the length does not tell how long the password is.
    val padded = plain.copyOf((plain.size + PADDING - 1) / PADDING * PADDING).also { it.fill(' '.code.toByte(), plain.size) }
    val base64 = Base64.getUrlEncoder().withoutPadding()
    return Json.encodeToString(
        PairingEnvelope(1, base64.encodeToString(ownPoint), base64.encodeToString(iv), base64.encodeToString(cipher.doFinal(padded))),
    )
}

private fun newKeyPair(): KeyPair =
    KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

/** 32 bytes, big-endian: BigInteger adds a sign byte or drops leading zeros. */
private fun BigInteger.toFixedBytes(): ByteArray {
    val bytes = toByteArray()
    return if (bytes.size >= 32) bytes.copyOfRange(bytes.size - 32, bytes.size) else ByteArray(32 - bytes.size) + bytes
}

private const val LABEL = "zen-read pair v1"
private const val POINT_SIZE = 65
private const val UNCOMPRESSED: Byte = 4
private const val IV_SIZE = 12
private const val PADDING = 256
private val CODE = Regex("1\\.([A-Za-z0-9_-]{22})\\.([A-Za-z0-9_-]{87})")
private val VERSION = Regex("^[0-9]{1,3}\\.")
