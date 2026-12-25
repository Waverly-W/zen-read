package com.zenread.data.sync.pairing

import android.content.Context
import android.content.pm.ApplicationInfo
import com.zenread.data.sync.SyncBackend
import com.zenread.data.sync.SyncSettingsRepository
import com.zenread.data.sync.engine.RemoteLayout
import com.zenread.data.sync.transport.SyncException
import com.zenread.data.sync.transport.await
import com.zenread.data.sync.transport.webdav.WebDavConfig
import com.zenread.data.sync.transport.webdav.WebDavRequestPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.GeneralSecurityException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Why the web client could not use the saved sync account. */
enum class PairingProblem {
    NOT_WEBDAV, NOT_HTTPS, INCOMPLETE,

    /** The server does not let the web client's pages in (CORS). */
    NOT_ALLOWED,
    WRONG_PASSWORD, DIGEST_ONLY, FORBIDDEN, NO_DATA, RATE_LIMITED, UNREACHABLE, SERVER_ERROR,
}

/** The saved account, found usable by the web client. */
class PairingAccount internal constructor(
    val url: String,
    val folder: String,
    val username: String,
    /** The address looks like one inside a home or office network. */
    val local: Boolean,
    internal val origin: String,
    internal val password: String,
) {
    override fun toString() = "PairingAccount(<redacted>)"
}

sealed interface PairingCheck {
    class Ready(val account: PairingAccount) : PairingCheck
    data class Blocked(val problem: PairingProblem) : PairingCheck
}

enum class PairingResult { SENT, EXPIRED, ALREADY_USED, OFFLINE, FAILED }

/**
 * Connects the web client to this app's WebDAV account: the page shows a QR code, the app scans it
 * and sends the account back, sealed so that only that page can open it ([sealPairingMessage]).
 */
@Singleton
class WebPairing internal constructor(
    /** The saved WebDAV account; null when another service or none is chosen. */
    private val saved: suspend () -> WebDavConfig?,
    httpClient: OkHttpClient,
    /** Development builds also pair with a web client served on the same machine. */
    private val developmentOrigin: String?,
) {
    @Inject
    constructor(@ApplicationContext context: Context, settings: SyncSettingsRepository, httpClient: OkHttpClient) : this(
        {
            settings.current().takeIf { it.backend == SyncBackend.WEBDAV }
                ?.let { WebDavConfig(it.webDavUrl, it.webDavUsername, settings.secrets().webDavPassword, it.webDavFolder) }
        },
        httpClient,
        DEVELOPMENT_ORIGIN.takeIf { context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 },
    )

    // Redirects are refused by the web client too, and could carry the password elsewhere.
    private val client = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    /**
     * Asks the server what a browser would ask it on behalf of the web client. The password goes
     * nowhere but to that server. Nothing is written there.
     */
    suspend fun check(): PairingCheck = withContext(Dispatchers.IO) {
        try {
            PairingCheck.Ready(checked())
        } catch (e: Blocked) {
            PairingCheck.Blocked(e.problem)
        } catch (e: SyncException) {
            PairingCheck.Blocked(
                when (e) {
                    is SyncException.RateLimited -> PairingProblem.RATE_LIMITED
                    is SyncException.Config -> PairingProblem.INCOMPLETE
                    else -> PairingProblem.UNREACHABLE
                },
            )
        }
    }

    private suspend fun checked(): PairingAccount {
        val config = saved() ?: throw Blocked(PairingProblem.NOT_WEBDAV)
        val root = config.baseUrl()
        val development = developmentOrigin?.takeIf { root.host == "localhost" }
        if (!root.isHttps && development == null) throw Blocked(PairingProblem.NOT_HTTPS)
        if (config.username.isEmpty() || ':' in config.username || config.password.isEmpty()) throw Blocked(PairingProblem.INCOMPLETE)
        val origin = development ?: WEB_ORIGIN
        val policy = WebDavRequestPolicy.forAccount(root, config.username)
        val target = root.newBuilder().addPathSegments(RemoteLayout.MANIFEST).build()
        for ((method, headers) in WEB_REQUESTS) preflight(target, origin, method, headers, policy)
        read(target, origin, config, policy)
        return PairingAccount(
            url = config.url.trim(),
            folder = config.folderSegments().joinToString("/"),
            username = config.username,
            local = isLocal(root),
            origin = origin,
            password = config.password,
        )
    }

    /** The question a browser asks, without credentials, before it sends the real request. */
    private suspend fun preflight(target: HttpUrl, origin: String, method: String, headers: List<String>, policy: WebDavRequestPolicy) {
        val request = Request.Builder().url(target).method("OPTIONS", null)
            .header("Origin", origin)
            .header("Access-Control-Request-Method", method)
            .header("Access-Control-Request-Headers", headers.joinToString(","))
            .build()
        send(request, policy).use { response ->
            val methods = response.listed("Access-Control-Allow-Methods")
            val allowed = response.listed("Access-Control-Allow-Headers")
            // GET needs no permission by name. "*" counts for everything, as browsers still take it.
            val permitted = response.isSuccessful && response.admits(origin) &&
                (method == "GET" || method.lowercase() in methods || "*" in methods) &&
                ("*" in allowed || allowed.containsAll(headers))
            if (!permitted) throw Blocked(PairingProblem.NOT_ALLOWED)
        }
    }

    /** The web client's first request. */
    private suspend fun read(target: HttpUrl, origin: String, config: WebDavConfig, policy: WebDavRequestPolicy) {
        val request = Request.Builder().url(target)
            .header("Origin", origin)
            .header("Authorization", Credentials.basic(config.username, config.password, Charsets.UTF_8))
            .build()
        send(request, policy).use { response ->
            // A page cannot see even the status of an answer that does not admit it.
            if (!response.admits(origin)) throw Blocked(PairingProblem.NOT_ALLOWED)
            val problem = when (response.code) {
                200 -> return
                401 -> {
                    val challenge = response.headers("WWW-Authenticate").joinToString(",")
                    if (DIGEST.containsMatchIn(challenge) && !BASIC.containsMatchIn(challenge)) PairingProblem.DIGEST_ONLY else PairingProblem.WRONG_PASSWORD
                }
                403 -> PairingProblem.FORBIDDEN
                404 -> PairingProblem.NO_DATA
                else -> PairingProblem.SERVER_ERROR
            }
            throw Blocked(problem)
        }
    }

    private suspend fun send(request: Request, policy: WebDavRequestPolicy): Response {
        policy.beforeRequest()
        val response = client.newCall(request).await()
        policy.observe(response.code, response.header("Retry-After"))
        if (response.code == 429 || response.code == 503) {
            response.close()
            throw Blocked(PairingProblem.RATE_LIMITED)
        }
        return response
    }

    /** Reads a scanned QR code; [account] says which web client may be answered. */
    fun parse(text: String, account: PairingAccount): PairingScan = parsePairingCode(text, account.origin)

    /** Sends [account] to the page that showed [code]. */
    suspend fun send(code: PairingScan.Code, account: PairingAccount): PairingResult = withContext(Dispatchers.IO) {
        val message = try {
            sealPairingMessage(code, PairingPayload(account.url, account.folder, account.username, account.password))
        } catch (_: GeneralSecurityException) {
            return@withContext PairingResult.FAILED
        }
        val request = Request.Builder().url("${code.origin}/pair/v1/${code.session}").put(message.toRequestBody(JSON)).build()
        try {
            client.newCall(request).await().use { response ->
                when (response.code) {
                    204 -> PairingResult.SENT
                    404 -> PairingResult.EXPIRED
                    409 -> PairingResult.ALREADY_USED
                    else -> PairingResult.FAILED
                }
            }
        } catch (_: SyncException) {
            PairingResult.OFFLINE
        }
    }

    private class Blocked(val problem: PairingProblem) : Exception()

    companion object {
        const val WEB_ORIGIN = "https://zenread.magcraft.cn"
        internal const val DEVELOPMENT_ORIGIN = "http://localhost:4173"
        private val JSON = "application/json".toMediaType()
        private val DIGEST = Regex("(?:^|,)\\s*Digest\\s", RegexOption.IGNORE_CASE)
        private val BASIC = Regex("(?:^|,)\\s*Basic\\b", RegexOption.IGNORE_CASE)

        /** Every kind of request the web client makes (`web/src/sync/dav.ts`), with the headers it must ask for. */
        private val WEB_REQUESTS = listOf(
            "GET" to listOf("authorization"),
            "PROPFIND" to listOf("authorization", "content-type", "depth"),
            "PUT" to listOf("authorization", "content-type"),
            "MOVE" to listOf("authorization", "destination", "overwrite"),
        )
    }
}

private fun Response.admits(origin: String): Boolean = headers("Access-Control-Allow-Origin").singleOrNull()?.trim().let { it == "*" || it == origin }

private fun Response.listed(name: String): Set<String> =
    headers(name).flatMap { it.split(',') }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

internal fun isLocal(url: HttpUrl): Boolean {
    val host = url.host
    if (host == "localhost" || LOCAL_SUFFIXES.any(host::endsWith) || ('.' !in host && ':' !in host)) return true
    if (':' in host) return host == "::1" || host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd")
    val parts = host.split('.').map { it.toIntOrNull() ?: return false }
    if (parts.size != 4) return false
    return parts[0] == 10 || parts[0] == 127 || (parts[0] == 172 && parts[1] in 16..31) || (parts[0] == 192 && parts[1] == 168) ||
        (parts[0] == 100 && parts[1] in 64..127)
}

private val LOCAL_SUFFIXES = listOf(".local", ".lan", ".home.arpa", ".internal", ".ts.net")
