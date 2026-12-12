package com.animeav1

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AnimeAV1Plugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(AnimeAV1Provider())

        registerExtractorAPI(AnimeAVHLS())
        // Voe se resuelve con el extractor integrado de la app (Voe/Voe1/Voe2).
        // Solo los dominios de Byse; FileMoon no se usa para otros hosts.
        FileMoonExtractor.DOMAINS
            .filter { it.contains("byse", ignoreCase = true) }
            .forEach { registerExtractorAPI(FileMoonExtractor(it)) }
    }
}
