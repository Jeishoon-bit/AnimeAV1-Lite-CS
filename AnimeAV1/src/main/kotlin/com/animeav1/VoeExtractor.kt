package com.animeav1

import android.util.Base64
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * VOE propio: no depende del extractor Voe de la app.
 * voe.sx redirige a dominios que cambian (por ejemplo allisonargueworker.com),
 * y la página esconde los enlaces en un JSON ofuscado. Aquí se siguen los dos pasos.
 */
open class VoeExtractor : ExtractorApi() {
    override var name = "Voe"
    override var mainUrl = "https://voe.sx"
    override val requiresReferer = true

    companion object {
        private val REDIRECT_REGEX =
            Regex("""window\.location\.href\s*=\s*['\"]([^'\"]+)['\"]""")
        private val PATTERNS = listOf("@$", "^^", "~@", "%?", "*~", "!!", "#&")
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        private val HEADERS = mapOf("User-Agent" to USER_AGENT)

        private fun rot13(input: String): String = buildString(input.length) {
            for (c in input) {
                when (c) {
                    in 'A'..'Z' -> append((((c - 'A' + 13) % 26) + 'A'.code).toChar())
                    in 'a'..'z' -> append((((c - 'a' + 13) % 26) + 'a'.code).toChar())
                    else -> append(c)
                }
            }
        }

        private fun decodeBase64(value: String): String? {
            return try {
                val padded = value + "=".repeat((4 - value.length % 4) % 4)
                String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
            } catch (e: Exception) {
                null
            }
        }

        /** ROT13, quita marcas, base64, resta 3 a cada carácter, invierte y base64 otra vez. */
        fun decodePayload(encoded: String): JSONObject? {
            return try {
                var text = rot13(encoded)
                for (pattern in PATTERNS) text = text.replace(pattern, "")
                text = decodeBase64(text) ?: return null
                text = text.map { (it.code - 3).toChar() }.joinToString("").reversed()
                val json = decodeBase64(text) ?: return null
                JSONObject(json)
            } catch (e: Exception) {
                null
            }
        }
    }

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        var pageUrl = url
        var page = runCatching { app.get(url, headers = HEADERS, referer = referer, timeout = 20L).text }
            .getOrNull() ?: return

        // La primera página solo trae un salto en JavaScript.
        repeat(2) {
            val redirect = REDIRECT_REGEX.find(page)?.groupValues?.getOrNull(1)?.trim()
            if (redirect.isNullOrBlank() || !redirect.startsWith("http")) return@repeat
            pageUrl = redirect
            page = runCatching {
                app.get(redirect, headers = HEADERS, referer = url, timeout = 20L).text
            }.getOrNull() ?: return
        }

        val encoded = findPayload(page) ?: return
        val data = decodePayload(encoded) ?: return
        val origin = originOf(pageUrl)

        val m3u8 = data.optString("source").takeIf { it.startsWith("http") }
        if (m3u8 != null) {
            callback.invoke(
                newExtractorLink(name, name, m3u8, ExtractorLinkType.M3U8) {
                    this.referer = "$origin/"
                    this.quality = Qualities.Unknown.value
                    this.headers = mapOf("Referer" to "$origin/", "Origin" to origin)
                }
            )
        }

        val mp4 = data.optString("direct_access_url").takeIf { it.startsWith("http") }
        if (mp4 != null) {
            callback.invoke(
                newExtractorLink("$name MP4", "$name MP4", mp4, ExtractorLinkType.VIDEO) {
                    this.referer = pageUrl
                    this.quality = Qualities.Unknown.value
                    this.headers = mapOf("Referer" to "$origin/", "Origin" to origin)
                }
            )
        }
    }

    // El JSON ofuscado vive en <script type="application/json">["…"]</script>
    private fun findPayload(html: String): String? {
        val regex = Regex("""<script[^>]*type=['\"]application/json['\"][^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
        for (match in regex.findAll(html)) {
            val raw = match.groupValues[1].trim()
            if (!raw.startsWith("[\"")) continue
            val array = runCatching { JSONArray(raw) }.getOrNull() ?: continue
            val value = array.optString(0, "")
            if (value.isNotBlank()) return value
        }
        return null
    }

    private fun originOf(url: String): String {
        return runCatching {
            val uri = java.net.URI(url)
            "${uri.scheme}://${uri.host}".lowercase(Locale.ROOT)
        }.getOrDefault("https://voe.sx")
    }
}
