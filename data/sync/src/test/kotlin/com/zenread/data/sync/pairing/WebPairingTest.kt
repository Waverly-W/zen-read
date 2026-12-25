package com.zenread.data.sync.pairing

import com.zenread.data.sync.transport.webdav.WebDavConfig
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WebPairingTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val origin = WebPairing.DEVELOPMENT_ORIGIN
    private var user = "reader"

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.close()

    private fun pairing(config: WebDavConfig?, development: String? = origin) = WebPairing({ config }, OkHttpClient(), development)

    /** Another user name each time: the request brake is kept per account for the whole process. */
    private fun config(url: String = server.url("/dav").toString(), password: String = "secret") =
        WebDavConfig(url, user, password, "/Apps/ Zen /")

    private val permission = mapOf(
        "Access-Control-Allow-Origin" to origin,
        "Access-Control-Allow-Methods" to "GET, PUT, MOVE, PROPFIND, OPTIONS",
        "Access-Control-Allow-Headers" to "Authorization, Content-Type, Depth, Destination, Overwrite",
    )

    private fun answer(options: (RecordedRequest) -> MockResponse, get: MockResponse = response(200)) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return if (request.method == "OPTIONS") options(request) else get
            }
        }
    }

    private fun response(code: Int, headers: Map<String, String> = permission) =
        MockResponse.Builder().code(code).apply { headers.forEach { (name, value) -> addHeader(name, value) } }.build()

    private fun problem(check: PairingCheck) = (check as PairingCheck.Blocked).problem

    @Test
    fun anAllowedServerIsReady_andThePasswordIsOnlyInTheRealRequest() = runBlocking {
        answer({ response(204) })
        val account = (pairing(config()).check() as PairingCheck.Ready).account
        assertEquals("Apps/Zen", account.folder)
        assertEquals("reader", account.username)
        assertTrue(account.local)
        assertFalse("secret" in account.toString())
        assertEquals(listOf("GET", "PROPFIND", "PUT", "MOVE"), requests.dropLast(1).map { it.headers["Access-Control-Request-Method"] })
        requests.dropLast(1).forEach { assertNull(it.headers["Authorization"]) }
        assertEquals("GET", requests.last().method)
        assertTrue(requests.last().headers["Authorization"]!!.startsWith("Basic "))
        assertEquals("/dav/Apps/Zen/ZenRead/v1/manifest.json", requests.last().url.encodedPath)
        requests.forEach { assertEquals(origin, it.headers["Origin"]) }
    }

    @Test
    fun serversThatEchoTheQuestionOrAllowEverythingAreReady() = runBlocking {
        answer({ request ->
            response(200, mapOf("Access-Control-Allow-Origin" to origin, "Access-Control-Allow-Methods" to request.headers["Access-Control-Request-Method"]!!, "Access-Control-Allow-Headers" to request.headers["Access-Control-Request-Headers"]!!))
        })
        assertTrue(pairing(config()).check() is PairingCheck.Ready)
        val any = mapOf("Access-Control-Allow-Origin" to "*", "Access-Control-Allow-Methods" to "*", "Access-Control-Allow-Headers" to "*")
        answer({ response(204, any) }, response(200, any))
        assertTrue(pairing(config()).check() is PairingCheck.Ready)
    }

    @Test
    fun aServerThatDoesNotAdmitThePageIsBlockedBeforeThePasswordIsUsed() = runBlocking {
        val refusals = listOf(
            response(401, emptyMap()),
            response(204, emptyMap()),
            response(401),
            response(302),
            response(204, permission + ("Access-Control-Allow-Origin" to "https://other.example")),
            response(204, permission + ("Access-Control-Allow-Methods" to "GET, PROPFIND, PUT")),
            response(204, permission + ("Access-Control-Allow-Headers" to "Authorization, Content-Type")),
        )
        for (refusal in refusals) {
            requests.clear()
            answer({ refusal })
            assertEquals(PairingProblem.NOT_ALLOWED, problem(pairing(config()).check()))
            assertTrue(requests.all { it.headers["Authorization"] == null })
        }
        answer({ response(204) }, response(200, emptyMap()))
        assertEquals(PairingProblem.NOT_ALLOWED, problem(pairing(config()).check()))
    }

    @Test
    fun theRealRequestTellsWhatElseIsWrong() = runBlocking {
        val cases = listOf(
            response(401, permission + ("WWW-Authenticate" to "Basic realm=\"x\"")) to PairingProblem.WRONG_PASSWORD,
            response(401, permission + ("WWW-Authenticate" to "Digest realm=\"x\", nonce=\"y\"")) to PairingProblem.DIGEST_ONLY,
            response(401, permission + ("WWW-Authenticate" to "Digest realm=\"x\", Basic realm=\"x\"")) to PairingProblem.WRONG_PASSWORD,
            response(403) to PairingProblem.FORBIDDEN,
            response(404) to PairingProblem.NO_DATA,
            response(500) to PairingProblem.SERVER_ERROR,
            response(302) to PairingProblem.SERVER_ERROR,
            response(503) to PairingProblem.RATE_LIMITED,
        )
        for ((get, expected) in cases) {
            answer({ response(204) }, get)
            assertEquals(expected, problem(pairing(config()).check()))
        }
        // The brake holds: nothing more is sent.
        requests.clear()
        assertEquals(PairingProblem.RATE_LIMITED, problem(pairing(config()).check()))
        assertEquals(0, requests.size)
    }

    @Test
    fun settingsThatTheWebClientCannotUseSendNothing() = runBlocking {
        answer({ response(204) })
        assertEquals(PairingProblem.NOT_WEBDAV, problem(pairing(null).check()))
        assertEquals(PairingProblem.NOT_HTTPS, problem(pairing(config(), development = null).check()))
        assertEquals(PairingProblem.INCOMPLETE, problem(pairing(config(password = "")).check()))
        assertEquals(PairingProblem.INCOMPLETE, problem(pairing(config(url = "nas")).check()))
        user = "a:b"
        assertEquals(PairingProblem.INCOMPLETE, problem(pairing(config()).check()))
        assertEquals(0, requests.size)
        user = "offline"
        val gone = config()
        server.close()
        assertEquals(PairingProblem.UNREACHABLE, problem(pairing(gone).check()))
    }

    @Test
    fun sendPutsTheSealedMessageAndReportsTheAnswer() = runBlocking {
        val code = PairingScan.Code(server.url("/").toString().removeSuffix("/"), "A".repeat(22), PAGE_KEY)
        val account = PairingAccount("https://nas.example/dav", "", "reader", local = false, origin = origin, password = "secret")
        val cases = mapOf(204 to PairingResult.SENT, 404 to PairingResult.EXPIRED, 409 to PairingResult.ALREADY_USED, 429 to PairingResult.FAILED)
        for ((status, expected) in cases) {
            answer({ response(204) }, response(status, emptyMap()))
            assertEquals(expected, pairing(null).send(code, account))
        }
        val sent = requests.last()
        assertEquals("PUT", sent.method)
        assertEquals("/pair/v1/${"A".repeat(22)}", sent.url.encodedPath)
        val body = sent.body!!.utf8()
        assertTrue(body.startsWith("{\"v\":1,"))
        assertFalse("secret" in body || "reader" in body)
        server.close()
        assertEquals(PairingResult.OFFLINE, pairing(null).send(code, account))
    }

    @Test
    fun localAddresses() {
        listOf("https://192.168.1.2/", "https://10.0.0.1/", "https://172.20.0.1/", "https://100.74.1.1/", "https://nas/", "https://nas.local/", "https://[fd00::1]/")
            .forEach { assertTrue(it, isLocal(it.toHttpUrl())) }
        listOf("https://nas.example.com/", "https://172.32.0.1/", "https://8.8.8.8/", "https://10.example.com/", "https://[2001:db8::1]/")
            .forEach { assertFalse(it, isLocal(it.toHttpUrl())) }
    }

    private companion object {
        /** The curve's base point: any valid public key does. */
        val PAGE_KEY = "046b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c2964fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
