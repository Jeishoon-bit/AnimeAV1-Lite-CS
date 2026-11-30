package com.animeav1

import android.util.Log
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.*
import java.net.URI
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Extractores personalizados portados de Kraptor123/Cs-Karma (AnimeAV/Extractorlar.kt):
 * - AnimeAVHLS (player.zilla-networks.com)
 * - Mp4Upload (www.mp4upload.com)
 * - AnimeavUPNS (animeav1.uns.bio)
 */
class AnimeAVHLS : ExtractorApi() {
    override var name = "AnimeAVHLS"
    override var mainUrl = "https://player.zilla-networks.com"
    override val requiresReferer = false

    companion object {
        private val FILE_M3U8_REGEX = Regex("""file:\s*["']([^"']+\.m3u8[^"']*)["']""")
    }

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val targetUrl = url.replace("/play/", "/m3u8/")
        val customHeaders = mapOf("sec-fetch-site" to "same-origin")
        val response = app.get(targetUrl, headers = customHeaders).text
        val realM3u8 = FILE_M3U8_REGEX.find(response)?.groupValues?.get(1)
        val finalUrl = realM3u8 ?: targetUrl
        callback.invoke(
            newExtractorLink(
                source = name,
                name = name,
                url = finalUrl,
                type = ExtractorLinkType.M3U8
            ) {
                this.quality = Qualities.Unknown.value
                this.headers = customHeaders
            }
        )
    }
}

open class Mp4Upload : ExtractorApi() {
    override var name = "Mp4Upload"
    override var mainUrl = "https://www.mp4upload.com"
    override val requiresReferer = true

    companion object {
        private val SRC_REGEX = Regex("""player\.src\("(.*?)"""")
        private val SRC_REGEX_2 = Regex("""player\.src\([\w\W]*src: "(.*?)"""")
        private val ID_MATCH = Regex("""mp4upload\.com/(embed-|)([A-Za-z0-9]*)""")
    }

    override suspend fun getUrl(url: String, referer: String?): List<ExtractorLink>? {
        val id = ID_MATCH.find(url)?.groupValues?.get(2)
        val realUrl = if (id != null) "$mainUrl/embed-$id.html" else url
        val response = app.get(realUrl)
        val unpackedText = getAndUnpack(response.text)
        val quality = unpackedText.lowercase()
            .substringAfter(" height=", "")
            .substringBefore(" ")
            .toIntOrNull()
            ?: Qualities.Unknown.value
        val videoUrl = SRC_REGEX.find(unpackedText)?.groupValues?.get(1)
            ?: SRC_REGEX_2.find(unpackedText)?.groupValues?.get(1)
        if (videoUrl.isNullOrBlank()) {
            Log.d("Mp4Upload", "Video not found for $realUrl")
            return null
        }
        return listOf(
            newExtractorLink(
                source = name,
                name = this.name,
                url = videoUrl
            ) {
                this.referer = url
                this.quality = quality
            }
        )
    }
}

class AnimeavUPNS : ExtractorApi() {
    override val name = "AnimeAVUpns"
    override val mainUrl = "https://animeav1.uns.bio"
    override val requiresReferer = true

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:134.0) Gecko/20100101 Firefox/134.0"
        private const val AES_KEY = "kiemtienmua911ca"
        private val IV_LIST = listOf("1234567890oiuytr", "0123456789abcdef")
        private val SOURCE_REGEX = Regex(""""source":"(.*?)"""")
    }

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val headers = mapOf("User-Agent" to USER_AGENT)
        val hash = url.substringAfterLast("#").substringAfter("/")
        val baseurl = getBaseUrl(url)
        val encoded = app.get("$baseurl/api/v1/video?id=$hash", headers = headers).text
            .trim()
            .replace("\n", "")
            .replace("\r", "")
        if (encoded.length < 32 || !encoded.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return
        }
        val decryptedText = IV_LIST.firstNotNullOfOrNull { iv ->
            try {
                AesHelper.decryptAES(encoded, AES_KEY, iv)
            } catch (e: Exception) {
                null
            }
        } ?: return
        val m3u8 = SOURCE_REGEX.find(decryptedText)?.groupValues?.get(1)?.replace("\\/", "/") ?: return
        if (m3u8.isBlank()) return
        callback.invoke(
            newExtractorLink(
                this.name,
                this.name,
                m3u8,
                type = ExtractorLinkType.M3U8
            ) {
                this.referer = "$baseurl/"
                this.quality = Qualities.Unknown.value
                this.headers = headers
            }
        )
    }

    private fun getBaseUrl(url: String): String {
        return try {
            URI(url).let { "${it.scheme}://${it.host}" }
        } catch (e: Exception) {
            mainUrl
        }
    }
}

object AesHelper {
    private const val TRANSFORMATION = "AES/CBC/PKCS5PADDING"

    fun decryptAES(inputHex: String, key: String, iv: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val secretKey = SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES")
        val ivSpec = IvParameterSpec(iv.toByteArray(Charsets.UTF_8))
        cipher.init(Cipher.DECRYPT_MODE, secretKey, ivSpec)
        val decryptedBytes = cipher.doFinal(inputHex.hexToByteArray())
        return String(decryptedBytes, Charsets.UTF_8)
    }

    private fun String.hexToByteArray(): ByteArray {
        check(length % 2 == 0) { "Hex string must have an even length" }
        return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
