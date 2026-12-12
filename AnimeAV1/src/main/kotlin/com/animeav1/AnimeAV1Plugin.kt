package com.animeav1

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AnimeAV1Plugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(AnimeAV1Provider())

        registerExtractorAPI(AnimeAVHLS())
        // Extractor propio de Voe (sin dependencia del extractor integrado de la app).
        registerExtractorAPI(AnimeAVVoe())
        // Solo los dominios de Byse; FileMoon no se usa.
        FileMoonExtractor.DOMAINS
            .filter { it.contains("byse", ignoreCase = true) }
            .forEach { registerExtractorAPI(FileMoonExtractor(it)) }
    }
}
