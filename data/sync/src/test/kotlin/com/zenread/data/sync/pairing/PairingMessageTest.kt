package com.zenread.data.sync.pairing

import java.io.File
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Contract with the web client: its `test/unit/pairing.test.ts` opens the same message. */
class PairingMessageTest {
    private val fixture = Json.parseToJsonElement(File("../../web/test/fixtures/pairing/v1.json").readText()).jsonObject
    private fun text(name: String) = fixture.getValue(name).jsonPrimitive.content
    private fun bytes(text: String): ByteArray = Base64.getUrlDecoder().decode(text)
    private val origin = WebPairing.WEB_ORIGIN
    private val account = fixture.getValue("account").jsonObject.mapValues { it.value.jsonPrimitive.content }
    private val payload = PairingPayload(account.getValue("baseURL"), account.getValue("folder"), account.getValue("username"), account.getValue("password"))

    @Test
    fun sealsExactlyTheSharedMessage() {
        val code = parsePairingCode(text("code"), origin) as PairingScan.Code
        val point = bytes(Json.parseToJsonElement(text("message")).jsonObject.getValue("key").jsonPrimitive.content)
        val curve = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java)
        val factory = KeyFactory.getInstance("EC")
        val keys = KeyPair(
            factory.generatePublic(ECPublicKeySpec(ECPoint(BigInteger(1, point.copyOfRange(1, 33)), BigInteger(1, point.copyOfRange(33, 65))), curve)),
            factory.generatePrivate(ECPrivateKeySpec(BigInteger(1, bytes(text("phonePrivateKey"))), curve)),
        )
        assertEquals(text("message"), sealPairingMessage(code, payload, keys, bytes(text("iv"))))
    }

    @Test
    fun everyMessageIsNew_andHidesTheLengthOfThePassword() {
        val code = parsePairingCode(text("code"), origin) as PairingScan.Code
        val short = sealPairingMessage(code, PairingPayload("https://a", "", "u", "1"))
        val long = sealPairingMessage(code, PairingPayload("https://a", "", "u", "1".repeat(60)))
        assertEquals(short.length, long.length)
        assertNotEquals(short, sealPairingMessage(code, PairingPayload("https://a", "", "u", "1")))
    }

    @Test
    fun aKeyOutsideTheCurveIsRefused() {
        val code = PairingScan.Code(origin, "A".repeat(22), byteArrayOf(4) + ByteArray(64) { 5 })
        assertThrows(GeneralSecurityException::class.java) { sealPairingMessage(code, payload) }
    }

    @Test
    fun onlyCodesOfTheWebClientCount() {
        val code = text("code")
        assertTrue(parsePairingCode(" $code\n", origin) is PairingScan.Code)
        assertEquals(PairingScan.NewerVersion, parsePairingCode(code.replace("/pair/1.", "/pair/2."), origin))
        listOf(
            "", "hello", "$origin/app/", "$origin/app/#/pair/", code.dropLast(1), "$code.x",
            code.replace("https://", "http://"), code.replace("magcraft.cn", "magcraft.cn.evil.example"),
            code.replace("https://", "https://evil.example/?"),
        ).forEach { assertEquals(it, PairingScan.Unknown, parsePairingCode(it, origin)) }
    }
}
