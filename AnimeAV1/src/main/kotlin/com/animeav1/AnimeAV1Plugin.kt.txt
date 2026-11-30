package com.animeav1

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AnimeAV1Plugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(AnimeAV1Provider())

        // Extractor propio para el dominio de Byse (byselapuix.com).
        // El resto de hosts (Voe, Filemoon, Dood, StreamWish, etc.) los resuelven
        // automáticamente los extractores incluidos en la app CloudStream.
        registerExtractorAPI(ByseLapuix())
    }
}
