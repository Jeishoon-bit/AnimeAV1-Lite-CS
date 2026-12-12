package com.animeav1

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.*

/**
 * Extractor HLS del sitio (player.zilla-networks.com), portado de Kraptor123/Cs-Karma.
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
