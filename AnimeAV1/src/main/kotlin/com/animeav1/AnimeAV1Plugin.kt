package com.animeav1

import android.content.Context
import com.lagradost.cloudstream3.extractors.PixelDrain
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AnimeAV1Plugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(AnimeAV1Provider())

        // Sistema completo de extractores de Cs-Karma + Byse (FileMoonExtractor cubre filemoon.* y byselapuix.com/byse*)
        registerExtractorAPI(Mp4Upload())
        registerExtractorAPI(PixelDrain())
        registerExtractorAPI(AnimeAVHLS())
        registerExtractorAPI(AnimeavUPNS())
        // VOE propio: funciona aunque la app traiga un extractor Voe viejo.
        registerExtractorAPI(VoeExtractor())
        FileMoonExtractor.DOMAINS.forEach { registerExtractorAPI(FileMoonExtractor(it)) }
    }
}
