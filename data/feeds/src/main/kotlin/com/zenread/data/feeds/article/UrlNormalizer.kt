// The tracking parameters are a selection from the ClearURLs rules
// (https://github.com/ClearURLs/Rules, data.min.json "globalRules" and the
// instagram and bilibili providers, LGPL-3.0) plus the WeChat share parameters listed in
// docs/feeds.md §6.3. Only the parameter names are taken; no code is copied.
package com.zenread.data.feeds.article

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Normalises an article URL so that the same article shared from different
 * places maps to one key (docs/feeds.md §6.3):
 *
 * - scheme and host lower-cased, default port and fragment dropped;
 * - tracking parameters (`utm_*`, `spm`, `from`, `fbclid`, …) removed;
 * - the remaining parameters sorted by name (stable, so repeated names keep
 *   their order); existing percent-escapes are kept, other characters are
 *   escaped the way OkHttp does (so `==` and `%3D%3D` agree);
 * - WeChat articles (`mp.weixin.qq.com/s`) keep only `__biz`, `mid`, `idx` and
 *   `sn`, and `/s/<id>` links keep no parameters at all.
 *
 * Anything that is not an http(s) URL is returned trimmed but otherwise as is.
 */
object UrlNormalizer {
    /** Exact parameter names (compared case-insensitively). */
    private val TRACKING_NAMES = setOf(
        // ClearURLs global rules.
        "yclid", "_openstat", "fb_action_ids", "fb_action_types", "fb_source", "fb_ref", "fbclid",
        "action_object_map", "action_type_map", "action_ref_map", "gs_l", "mkt_tok", "gclid", "dclid",
        "msclkid", "twclid", "srsltid", "cmpid", "_ga", "_gl", "__twitter_impression",
        "wtrid", "spm", "tracking_source", "__hsfp", "__hssc", "__hstc", "_hsenc", "hsctatracking",
        "mc_eid", "mc_cid", "mc_tc", "ml_subscriber", "ml_subscriber_hash", "oly_anon_id", "oly_enc_id",
        "rb_clickid", "s_cid", "vero_conv", "vero_id", "wickedid",
        // ClearURLs instagram and bilibili providers; they show up on shared links everywhere.
        "igshid", "igsh", "spm_id_from", "vd_source", "share_source", "share_medium", "share_plat",
        "share_from", "share_tag", "share_session_id", "unique_k",
        // docs/feeds.md §6.3.
        "from", "isappinstalled", "scene", "share_token",
    )

    /** Parameter name prefixes (compared case-insensitively). */
    private val TRACKING_PREFIXES = listOf("utm_", "mtm_", "ga_", "otm_", "itm_", "hmb_")

    private const val WECHAT_HOST = "mp.weixin.qq.com"
    private val WECHAT_KEPT = setOf("__biz", "mid", "idx", "sn")

    fun normalize(url: String): String {
        val trimmed = url.trim()
        val parsed = trimmed.toHttpUrlOrNull() ?: return trimmed
        val builder = parsed.newBuilder().fragment(null)
        val params = queryPairs(parsed)
        val kept = if (parsed.host == WECHAT_HOST && isWeChatArticle(parsed)) {
            if (parsed.pathSegments.size >= 2 && parsed.pathSegments[1].isNotEmpty()) {
                emptyList()
            } else {
                params.filter { decode(it.first) in WECHAT_KEPT }
            }
        } else {
            params.filterNot { isTracking(decode(it.first)) }
        }
        builder.encodedQuery(null)
        for ((name, value) in kept.sortedBy { decode(it.first) }) {
            builder.addEncodedQueryParameter(name, value)
        }
        return builder.build().toString()
    }

    /** Whether a parameter name is a known tracking parameter. */
    fun isTracking(name: String): Boolean {
        val lower = name.lowercase()
        return lower in TRACKING_NAMES || TRACKING_PREFIXES.any { lower.startsWith(it) }
    }

    private fun isWeChatArticle(url: HttpUrl): Boolean = url.pathSegments.firstOrNull() == "s"

    /** Query as encoded (name, value?) pairs; empty pieces (`a=1&&b=2`) are dropped. */
    private fun queryPairs(url: HttpUrl): List<Pair<String, String?>> {
        val query = url.encodedQuery ?: return emptyList()
        return query.split('&').filter { it.isNotEmpty() }.map { piece ->
            val eq = piece.indexOf('=')
            if (eq < 0) piece to null else piece.substring(0, eq) to piece.substring(eq + 1)
        }
    }

    private fun decode(encoded: String): String = try {
        java.net.URLDecoder.decode(encoded, "UTF-8")
    } catch (_: IllegalArgumentException) {
        encoded
    }
}
