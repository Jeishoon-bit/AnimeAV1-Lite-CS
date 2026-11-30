package com.animeav1

import com.lagradost.cloudstream3.extractors.ByseSX

/**
 * Respaldo para el dominio actual de Byse usado por animeav1.com (byselapuix.com).
 * Reutiliza el extractor público [ByseSX] incluido en la librería de CloudStream: esta clase
 * solo fija el dominio para que `loadExtractor` lo reconozca; la lógica de descifrado y
 * obtención del HLS queda en la librería.
 */
class ByseLapuix : ByseSX() {
    override val name = "Byse"
    override val mainUrl = "https://byselapuix.com"
}
