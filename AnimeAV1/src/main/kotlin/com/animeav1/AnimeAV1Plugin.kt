package com.animeav1

import android.content.Context
import com.lagradost.cloudstream3.extractors.Voe
import com.lagradost.cloudstream3.extractors.Voe1
import com.lagradost.cloudstream3.extractors.Voe2
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AnimeAV1Plugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(AnimeAV1Provider())

        registerExtractorAPI(AnimeAVHLS())
        // Extractores integrados de Cloudstream para Voe y sus espejos.
        registerExtractorAPI(Voe())
        registerExtractorAPI(Voe1())
        registerExtractorAPI(Voe2())
        // Solo los dominios de Byse; FileMoon no se usa.
        FileMoonExtractor.DOMAINS
            .filter { it.contains("byse", ignoreCase = true) }
            .forEach { registerExtractorAPI(FileMoonExtractor(it)) }
    }
}
