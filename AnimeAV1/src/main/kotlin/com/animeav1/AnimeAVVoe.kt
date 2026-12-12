package com.animeav1

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import android.util.Base64
import kotlinx.serialization.json.Json

class AnimeAVVoe : ExtractorApi() {
    override val name = "Voe"
    override val mainUrl = "https://voe.sx"
    override val requiresReferer = true

    private val redirectRegex = Regex("""window.location.href\s*=\s*'([^']+)'""")

    @Serializable
    private data class VoeDecrypted(
        val source: String? = null,
        @SerialName("direct_access_url") val directAccessUrl: String? = null
    )

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        var res = app.get(url, referer = referer)
        val redirectUrl = redirectRegex.find(res.document.data())?.groupValues?.getOrNull(1)
        if (redirectUrl != null) {
            res = app.get(redirectUrl, referer = referer)
        }

        val encodedString = res.document.selectFirst("script[type=application/json]")
            ?.data()?.trim()
            ?.substringAfter("[\"")
            ?.substringBeforeLast("\"]")

        if (encodedString == null) {
            println("encoded string not found.")
            return
        }

        val decryptedJson = decryptF7(encodedString)
        val m3u8 = decryptedJson?.source
        val mp4 = decryptedJson?.directAccessUrl

        if (m3u8 != null) {
            M3u8Helper.generateM3u8(
                name,
                m3u8,
                "$mainUrl/",
                headers = mapOf("Origin" to "$mainUrl/")
            ).forEach(callback)
        }

        if (mp4 != null) {
            callback.invoke(
                newExtractorLink(
                    source = "$name MP4",
                    name = "$name MP4",
                    url = mp4,
                    type = INFER_TYPE
                ) {
                    this.referer = url
                    this.quality = Qualities.Unknown.value
                }
            )
        }
    }

    private fun decryptF7(p8: String): VoeDecrypted? {
        return try {
            val vF = rot13(p8)
            val vF2 = replacePatterns(vF)
            val vF3 = removeUnderscores(vF2)
            val vF4Bytes = Base64.decode(vF3, Base64.DEFAULT)
            val vF4 = String(vF4Bytes, Charsets.ISO_8859_1)
            val vF5 = charShift(vF4, 3)
            val vF6 = vF5.reversed()
            val vAtobBytes = Base64.decode(vF6, Base64.DEFAULT)
            val vAtob = String(vAtobBytes, Charsets.UTF_8)
            Json { ignoreUnknownKeys = true }.decodeFromString<VoeDecrypted>(vAtob)
        } catch (e: Exception) {
            println("Decryption error: ${e.message}")
            null
        }
    }

    private fun rot13(input: String): String {
        return input.map { c ->
            when (c) {
                in 'A'..'Z' -> ((c - 'A' + 13) % 26 + 'A'.code).toChar()
                in 'a'..'z' -> ((c - 'a' + 13) % 26 + 'a'.code).toChar()
                else -> c
            }
        }.joinToString("")
    }

    private fun replacePatterns(input: String): String {
        val patterns = listOf("@$", "^^", "~@", "%?", "*~", "!!", "#&")
        return patterns.fold(input) { result, pattern ->
            result.replace(pattern, "_")
        }
    }

    private fun removeUnderscores(input: String): String = input.replace("_", "")

    private fun charShift(input: String, shift: Int): String {
        return input.map { (it.code - shift).toChar() }.joinToString("")
    }
}
