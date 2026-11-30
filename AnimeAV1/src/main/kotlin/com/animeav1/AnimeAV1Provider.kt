package com.animeav1

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.fasterxml.jackson.annotation.JsonProperty
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Locale
import java.util.TimeZone

class AnimeAV1Provider : MainAPI() {
    override var mainUrl = "https://animeav1.com"
    override var name = "AnimeAV1 Lite"
    override val hasMainPage = true
    override var lang = "es"
    override val hasQuickSearch = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(
        TvType.Anime,
        TvType.AnimeMovie,
        TvType.OVA
    )

    // Timeouts y carga secuencial optimizados para evitar saturación y cortes en Android TV
    override val getMainPageTimeoutMs = 30_000L
    override val searchTimeoutMs = 20_000L
    override val quickSearchTimeoutMs = 12_000L
    override val loadTimeoutMs = 25_000L
    override val loadLinksTimeoutMs = 25_000L

    init {
        sequentialMainPage = true
        sequentialMainPageDelay = 50L
        sequentialMainPageScrollDelay = 50L
    }

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        private val HEADERS = mapOf(
            "User-Agent" to USER_AGENT,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "es-ES,es;q=0.9"
        )

        // Regex precompilados en memoria única
        private val EPISODE_URL_NUM_REGEX = Regex("""/(\d+(?:\.\d+)?)/?$""")
        private val TEXT_NUM_REGEX = Regex("""(\d+(?:\.\d+)?)""")
        private val SCRIPT_EPISODES_START_REGEX = Regex("""episodes\s*:\s*\[""")
        private val SCRIPT_EMBEDS_START_REGEX = Regex("""embeds\s*:\s*\{""")
        private val SCRIPT_SUB_ARRAY_START_REGEX = Regex("""SUB\s*:\s*\[""")
        private val SCRIPT_DUB_ARRAY_START_REGEX = Regex("""DUB\s*:\s*\[""")
        // Par de servidor + URL dentro de cada entrada de embeds: {server:"Voe",url:"https://…"}
        private val EMBED_PAIR_REGEX =
            Regex("""server\s*:\s*"([^"]*)"\s*,\s*url\s*:\s*"([^"]+)""")
        private const val AUDIO_SUB = "SUB"
        private const val AUDIO_DUB = "DUB"
        private val SCRIPT_EPISODE_NUMBER_REGEX = Regex("""number\s*:\s*"?(\d+(?:\.\d+)?)"?""")
        private val SCRIPT_STATUS_REGEX = Regex("""status\s*:\s*(\d+)""")
        private val SCRIPT_CATEGORY_SLUG_REGEX = Regex("""category\s*:\s*\{[^}]*slug\s*:\s*"([^"]+)"""")
        private val SCRIPT_MEDIA_ID_REGEX = Regex("""media\s*:\s*\{\s*id\s*:\s*(\d+)""")
        private val SCRIPT_START_DATE_REGEX = Regex("""startDate\s*:\s*"(\d{4}-\d{2}-\d{2})"""")
        private val SCRIPT_NEXT_DATE_REGEX = Regex("""nextDate\s*:\s*"(\d{4}-\d{2}-\d{2})"""")
        private val SCRIPT_EN_TITLE_REGEX = Regex(""""en-us"\s*:\s*"([^"]+)"""")
        private val SEASON_TITLE_REGEX = Regex("""\s*\(?temporada.*?\)?""", RegexOption.IGNORE_CASE)
        private val TITLE_PREFIX_REGEX = Regex("""^(?:Portada|Póster)\s+de\s+""", RegexOption.IGNORE_CASE)
        private val M3U8_RES_REGEX = Regex("""RESOLUTION=\d+x(\d+)""", RegexOption.IGNORE_CASE)
        private val M3U8_NAME_RES_REGEX = Regex("""NAME=["']?(\d{3,4})p?["']?""", RegexOption.IGNORE_CASE)

        private const val MAX_QUICK_SEARCH_RESULTS = 10
    }

    override val mainPage = mainPageOf(
        MainPageData("En Emisión", "$mainUrl/catalogo?status=emision&order=latest_released&page=", false),
        MainPageData("Más Populares", "$mainUrl/catalogo?order=popular&page=", false),
        MainPageData("Últimos Añadidos", "$mainUrl/catalogo?order=latest_added&page=", false),
        MainPageData("Acción y Aventura", "macro:accion,aventura,deportes,artes-marciales", false),
        MainPageData("Fantasía y Sobrenatural", "macro:fantasia,sobrenatural,isekai,mahou-shoujo,mitologia", false),
        MainPageData("Romance y Comedia", "macro:romance,comedia,escolares", false),
        MainPageData("Ciencia Ficción", "macro:ciencia-ficcion,mecha,espacial", false),
        MainPageData("Drama y Vida Cotidiana", "macro:drama,recuentos-de-la-vida", false),
        MainPageData("Misterio y Suspenso", "macro:misterio,suspenso,terror,psicologico,detectives", false),
        MainPageData("Películas", "$mainUrl/catalogo?category=pelicula&order=latest_added&page=", false),
        MainPageData("OVAs y Especiales", "$mainUrl/catalogo?category=ova&category=especial&order=latest_added&page=", false)
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = if (request.data.startsWith("macro:")) {
            getMacroGenrePage(page, request.data.removePrefix("macro:"))
        } else {
            val url = "${request.data}$page"
            val doc = app.get(url, headers = HEADERS, timeout = 25L).document
            val defaultType = when {
                request.data.contains("pelicula") -> TvType.AnimeMovie
                request.data.contains("ova") -> TvType.OVA
                else -> TvType.Anime
            }
            parseCatalogCards(doc.select("div.grid article, article.group\\/item"), defaultType)
        }
        return newHomePageResponse(
            list = HomePageList(
                name = request.name,
                list = items,
                isHorizontalImages = request.horizontalImages
            ),
            hasNext = items.isNotEmpty()
        )
    }

    private suspend fun getMacroGenrePage(page: Int, rawSlugs: String): List<SearchResponse> {
        val slugs = rawSlugs.split(",").filter { it.isNotBlank() }
        if (slugs.isEmpty()) return emptyList()

        // 1 sola petición por página rotando los subgéneros del grupo para evitar saturación y timeouts en TV
        val slug = slugs[(page - 1) % slugs.size]
        val sitePage = ((page - 1) / slugs.size) + 1
        val url = "$mainUrl/catalogo?genre=$slug&order=popular&page=$sitePage"
        val doc = app.get(url, headers = HEADERS, timeout = 25L).document
        return parseCatalogCards(doc.select("div.grid article, article.group\\/item"))
    }

    private fun parseCatalogCards(
        elements: Iterable<Element>,
        defaultType: TvType = TvType.Anime,
        limit: Int = Int.MAX_VALUE
    ): List<SearchResponse> {
        val seenUrls = HashSet<String>(32)
        val results = ArrayList<SearchResponse>(24)
        for (element in elements) {
            if (results.size >= limit) break
            val item = element.toSearchResult(defaultType) ?: continue
            if (seenUrls.add(item.url)) {
                results.add(item)
            }
        }
        return results
    }

    private fun Element.toSearchResult(defaultType: TvType = TvType.Anime): SearchResponse? {
        val linkEl = selectFirst("a[href*=/media/], a[href*=/anime/], a") ?: return null
        val href = fixUrlNull(linkEl.attr("href")) ?: return null
        if (href == mainUrl || href == "$mainUrl/") return null

        val headingTitle = selectFirst("h3, h2, .title")?.text()?.trim()
        val imgEl = selectFirst("img")
        val rawTitle = if (!headingTitle.isNullOrBlank()) {
            headingTitle
        } else {
            imgEl?.attr("alt")?.replace(TITLE_PREFIX_REGEX, "")?.trim()
        }
        val title = rawTitle?.takeIf { it.isNotBlank() } ?: return null

        // Portada de máxima resolución: si hay srcset, tomar la URL de mayor ancho (última)
        val posterUrl = imgEl?.let { img ->
            val rawSrc = when {
                img.attr("data-src").isNotBlank() -> img.attr("data-src")
                img.attr("srcset").isNotBlank() -> img.attr("srcset").split(",")
                    .map { it.trim() }
                    .maxByOrNull { entry ->
                        entry.substringAfterLast(" ", "")
                            .removeSuffix("w")
                            .toIntOrNull() ?: 0
                    }
                    ?.substringBefore(" ")
                    ?.takeIf { it.isNotBlank() }
                    ?: img.attr("src")
                else -> img.attr("src")
            }
            fixUrlNull(rawSrc)
        }

        val badgeText = selectFirst(".text-subs, .type, header span.text-xs")?.text()?.trim()?.lowercase().orEmpty()
        val tvType = when {
            badgeText.contains("película") || badgeText.contains("pelicula") || badgeText.contains("movie") -> TvType.AnimeMovie
            badgeText.contains("ova") || title.contains("ova", ignoreCase = true) -> TvType.OVA
            badgeText.contains("especial") -> TvType.Anime
            else -> defaultType
        }
        return newAnimeSearchResponse(title, href, tvType) {
            this.posterUrl = posterUrl
        }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> {
        val clean = query.trim()
        if (clean.length < 2) return emptyList()
        val encoded = URLEncoder.encode(clean, "UTF-8")
        val searchUrl = "$mainUrl/catalogo?search=$encoded"
        val doc = app.get(searchUrl, headers = HEADERS, timeout = 8L).document
        return parseCatalogCards(
            doc.select("div.grid article, article.group\\/item"),
            TvType.Anime,
            MAX_QUICK_SEARCH_RESULTS
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(clean, "UTF-8")
        val searchUrl = "$mainUrl/catalogo?search=$encoded"
        val doc = app.get(searchUrl, headers = HEADERS, timeout = 12L).document
        return parseCatalogCards(doc.select("div.grid article, article.group\\/item"))
    }

    // Integración ligera con AniList GraphQL para portadas HD, banners, sinopsis y próximo episodio en emisión
    data class AniListTitle(val romaji: String? = null, val english: String? = null)
    data class AniListDate(val year: Int? = null)
    data class AniListCover(val extraLarge: String? = null, val large: String? = null)
    data class AniListNextAiring(
        val airingAt: Long? = null,
        val timeUntilAiring: Long? = null,
        val episode: Int? = null
    )
    data class AniListMedia(
        val id: Int? = null,
        val title: AniListTitle? = null,
        val coverImage: AniListCover? = null,
        val bannerImage: String? = null,
        val description: String? = null,
        val averageScore: Int? = null,
        val duration: Int? = null,
        val startDate: AniListDate? = null,
        val nextAiringEpisode: AniListNextAiring? = null
    )
    data class AniListData(@JsonProperty("Media") val media: AniListMedia? = null)
    data class AniListResponse(val data: AniListData? = null)
    data class AniListMeta(
        val id: Int? = null,
        val posterUrl: String? = null,
        val bannerUrl: String? = null,
        val description: String? = null,
        val score: Int? = null,
        val year: Int? = null,
        val duration: Int? = null,
        val englishTitle: String? = null,
        val romajiTitle: String? = null,
        val nextAiring: NextAiring? = null
    )

    private suspend fun queryAniList(query: String, variables: Map<String, Any>): AniListMeta? {
        return try {
            val payload = mapOf("query" to query, "variables" to variables)
            val res = app.post("https://graphql.anilist.co", json = payload, timeout = 5L).parsedSafe<AniListResponse>()
            val media = res?.data?.media ?: return null
            val nowSec = System.currentTimeMillis() / 1000L
            val nextAiringObj = media.nextAiringEpisode?.let { next ->
                val ep = next.episode
                val unixSec = next.airingAt
                    ?: next.timeUntilAiring?.takeIf { it > 0L }?.let { nowSec + it }
                if (ep != null && unixSec != null && unixSec > nowSec) {
                    NextAiring(episode = ep, unixTime = unixSec)
                } else {
                    null
                }
            }
            AniListMeta(
                id = media.id,
                posterUrl = media.coverImage?.extraLarge ?: media.coverImage?.large,
                bannerUrl = media.bannerImage,
                description = media.description,
                score = media.averageScore,
                year = media.startDate?.year,
                duration = media.duration,
                englishTitle = media.title?.english,
                romajiTitle = media.title?.romaji,
                nextAiring = nextAiringObj
            )
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun fetchAniListMetadata(title: String): AniListMeta? {
        val cleanTitle = title.replace(SEASON_TITLE_REGEX, "").trim()
        if (cleanTitle.isEmpty()) return null
        val detailFields =
            "title { romaji english } coverImage { extraLarge large } bannerImage description " +
                "averageScore duration startDate { year } " +
                "nextAiringEpisode { airingAt timeUntilAiring episode }"
        return queryAniList(
            query = "query (\$search: String) { Media(search: \$search, type: ANIME) { id $detailFields } }",
            variables = mapOf("search" to cleanTitle)
        )
    }

    override suspend fun load(url: String): LoadResponse? {
        val afterMedia = url.substringAfter("media/", "")
        val requestUrl = if (afterMedia.contains("/")) url.substringBeforeLast("/") else url
        val doc = app.get(requestUrl, headers = HEADERS, timeout = 15L).document
        val title = doc.selectFirst("h1")?.text()?.trim() ?: return null
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?: doc.selectFirst("img.poster, main img")?.attr("src")
        val description = doc.selectFirst("p.synopsis, .description, main p")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim()
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.trim()
        val tags = doc.select("a[href*=genre], a[href*=genero], a[href*=categoria], .genres a")
            .mapNotNull { it.text().trim().takeIf(String::isNotBlank) }
            .distinct()
        val svelteData = doc.select("script")
            .firstOrNull { it.data().contains("episodes:[") }
            ?.data()
            .orEmpty()
        val infoText = doc.selectFirst("main header, .anime-info, .details, main")?.text().orEmpty()
        val scriptStatus = SCRIPT_STATUS_REGEX.find(svelteData)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val showStatus = when (scriptStatus) {
            2 -> ShowStatus.Ongoing
            0 -> ShowStatus.Completed
            else -> when {
                infoText.contains("En emisión", ignoreCase = true) -> ShowStatus.Ongoing
                infoText.contains("Finalizado", ignoreCase = true) -> ShowStatus.Completed
                else -> null
            }
        }
        val scriptCategory = SCRIPT_CATEGORY_SLUG_REGEX.find(svelteData)?.groupValues?.getOrNull(1)?.lowercase()
        val tvType = when (scriptCategory) {
            "pelicula" -> TvType.AnimeMovie
            "ova" -> TvType.OVA
            "tv-anime", "ona", "especial" -> TvType.Anime
            else -> when {
                infoText.contains("Película", ignoreCase = true) || infoText.contains("pelicula", ignoreCase = true) -> TvType.AnimeMovie
                infoText.contains("OVA", ignoreCase = true) -> TvType.OVA
                else -> TvType.Anime
            }
        }

        val cleanBaseUrl = requestUrl.substringBefore('?').substringBefore('#').trimEnd('/')
        val mediaId = SCRIPT_MEDIA_ID_REGEX.find(svelteData)?.groupValues?.getOrNull(1)
        val startDateStr = SCRIPT_START_DATE_REGEX.find(svelteData)?.groupValues?.getOrNull(1)
        val scriptYear = startDateStr?.substringBefore("-")?.toIntOrNull()
        val scriptEnglishTitle = SCRIPT_EN_TITLE_REGEX.find(svelteData)?.groupValues?.getOrNull(1)
            ?.trim()?.takeIf { it.isNotBlank() }

        // Mapa opcional de miniaturas visibles en la sección de Episodios del DOM
        val domEpisodeThumbs = HashMap<String, String>(50)
        for (epCard in doc.select("section:has(h2:contains(Episodios)) article")) {
            val epHref = fixUrlNull(epCard.selectFirst("a[href*=/media/]")?.attr("href"))
                ?.substringBefore('?')?.substringBefore('#')?.trimEnd('/') ?: continue
            val thumb = fixUrlNull(epCard.selectFirst("img")?.attr("src")) ?: continue
            domEpisodeThumbs[epHref] = thumb
        }

        val seenEpisodes = HashSet<String>(64)
        val sortableEpisodes = ArrayList<Pair<Double, Episode>>(64)

        // 1. Extraer lista completa de episodios desde el payload embebido en <script> (evita el límite de 50 en DOM)
        for (script in doc.select("script")) {
            val scriptData = script.data()
            if (!scriptData.contains("episodes")) continue
            val epSlice = extractBalancedSlice(scriptData, SCRIPT_EPISODES_START_REGEX, '[', ']') ?: continue
            for (match in SCRIPT_EPISODE_NUMBER_REGEX.findAll(epSlice)) {
                val rawNum = match.groupValues[1]
                val sortNum = rawNum.toDoubleOrNull() ?: continue
                val epHref = "$cleanBaseUrl/$rawNum"
                if (!seenEpisodes.add(epHref)) continue
                val thumbUrl = domEpisodeThumbs[epHref]
                    ?: mediaId?.let { "https://cdn.animeav1.com/screenshots/$it/$rawNum.jpg" }
                sortableEpisodes.add(
                    sortNum to newEpisode(epHref) {
                        // "Episode N" bloquea que Kitsu sobrescriba con títulos en inglés ("1. Cheerful Kid")
                        // y filterName() de Cloudstream lo limpia a null para mostrar solo "Episodio N".
                        this.name = if (rawNum.contains(".")) "Episodio $rawNum" else "Episode ${sortNum.toInt()}"
                        this.episode = sortNum.toInt()
                        this.description = ""
                        this.posterUrl = thumbUrl
                    }
                )
            }
            if (sortableEpisodes.isNotEmpty()) break
        }

        // 2. Complementar con enlaces directos del DOM sin duplicar
        for (epEl in doc.select("a[href*=/ver/], a[href*=/episodio/], .episodes a, a[href*=/media/], a[href*=@]")) {
            val rawHref = fixUrlNull(epEl.attr("href")) ?: continue
            val epHref = rawHref.substringBefore('?').substringBefore('#').trimEnd('/')
            val isDirectMediaEp = EPISODE_URL_NUM_REGEX.containsMatchIn(epHref) && epHref.contains("/media/")
            val isWatchPath = epHref.contains("/ver/") || epHref.contains("/episodio/")
            if (!isDirectMediaEp && !isWatchPath) continue
            if (!seenEpisodes.add(epHref)) continue
            val epText = epEl.text().trim()
            val rawNum = EPISODE_URL_NUM_REGEX.find(epHref)?.groupValues?.getOrNull(1)
                ?: TEXT_NUM_REGEX.find(epText)?.groupValues?.getOrNull(1)
            val sortNum = rawNum?.toDoubleOrNull() ?: Double.MAX_VALUE
            val epInt = rawNum?.toDoubleOrNull()?.toInt()
            val thumbUrl = domEpisodeThumbs[epHref]
                ?: if (mediaId != null && rawNum != null) "https://cdn.animeav1.com/screenshots/$mediaId/$rawNum.jpg" else null
            sortableEpisodes.add(
                sortNum to newEpisode(epHref) {
                    val resolvedEp = epInt ?: (sortableEpisodes.size + 1)
                    this.name = if (rawNum != null && rawNum.contains(".")) "Episodio $rawNum" else "Episode $resolvedEp"
                    this.episode = resolvedEp
                    this.description = ""
                    this.posterUrl = thumbUrl
                }
            )
        }

        // 3. Fallback si no se encontraron episodios ni en script ni en DOM
        if (sortableEpisodes.isEmpty()) {
            val fallbackCount = if (tvType == TvType.AnimeMovie || tvType == TvType.OVA) 1 else 12
            for (i in 1..fallbackCount) {
                sortableEpisodes.add(
                    i.toDouble() to newEpisode("$cleanBaseUrl/$i") {
                        this.name = "Episode $i"
                        this.episode = i
                        this.description = ""
                        this.posterUrl = mediaId?.let { "https://cdn.animeav1.com/screenshots/$it/$i.jpg" }
                    }
                )
            }
        }

        sortableEpisodes.sortBy { it.first }
        val episodes = sortableEpisodes.map { it.second }

        // Fila de Recomendados / Relacionados reales del sitio
        val seenRecs = HashSet<String>(16)
        val recommendations = ArrayList<SearchResponse>(12)
        for (relEl in doc.select("section:has(h2:contains(Relacionados)) article")) {
            val recItem = relEl.toSearchResult() ?: continue
            val cleanRecUrl = recItem.url.substringBefore('?').substringBefore('#').trimEnd('/')
            if (cleanRecUrl == cleanBaseUrl || EPISODE_URL_NUM_REGEX.containsMatchIn(cleanRecUrl)) continue
            if (seenRecs.add(cleanRecUrl)) {
                recommendations.add(recItem)
            }
        }

        // Consultar exclusivamente AniList para portadas HD, banner panorámico, sinopsis y próximo estreno
        val aniListMeta = fetchAniListMetadata(title)
        val nowSeconds = System.currentTimeMillis() / 1000L
        val fallbackNextAiring = if (aniListMeta?.nextAiring == null && showStatus == ShowStatus.Ongoing) {
            val nextDateStr = SCRIPT_NEXT_DATE_REGEX.find(svelteData)?.groupValues?.getOrNull(1)
            val parsedUnix = nextDateStr?.let { parseUtcDateToUnixSeconds(it) }
            if (parsedUnix != null && parsedUnix > nowSeconds) {
                val nextEpNumber = (episodes.maxOfOrNull { it.episode ?: 0 } ?: 0) + 1
                NextAiring(episode = nextEpNumber, unixTime = parsedUnix)
            } else {
                null
            }
        } else {
            null
        }
        val resolvedNextAiring = if (showStatus != ShowStatus.Completed) {
            (aniListMeta?.nextAiring ?: fallbackNextAiring)?.takeIf { it.unixTime > nowSeconds }
        } else {
            null
        }
        val finalPoster = aniListMeta?.posterUrl ?: fixUrlNull(poster)
        val finalBanner = aniListMeta?.bannerUrl ?: aniListMeta?.posterUrl ?: fixUrlNull(poster)
        val finalPlot = cleanAniListHtml(aniListMeta?.description) ?: description
        val englishTitle = aniListMeta?.englishTitle?.trim()?.takeIf { it.isNotBlank() } ?: scriptEnglishTitle
        val displayTitle = englishTitle ?: title

        return newAnimeLoadResponse(displayTitle, requestUrl, tvType) {
            this.posterUrl = finalPoster
            this.backgroundPosterUrl = finalBanner
            this.plot = finalPlot
            this.tags = tags
            this.showStatus = showStatus
            this.nextAiring = resolvedNextAiring
            this.year = aniListMeta?.year ?: scriptYear
            this.duration = aniListMeta?.duration
            this.score = aniListMeta?.score?.let { Score.from100(it) }
            this.engName = englishTitle
            this.japName = aniListMeta?.romajiTitle
            if (recommendations.isNotEmpty()) {
                this.recommendations = recommendations
            }
            // El sitio no tiene URLs de episodio separadas por audio: el doblaje (DUB) se expone como
            // fuente etiquetada "Servidor · DUB" en loadLinks, junto a "Servidor · SUB" (japonés original).
            // No se crea una segunda entrada Dubbed en el mapa para no duplicar la misma lista de episodios.
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = app.get(data, headers = HEADERS, timeout = 20L).document

        // Sistema de fuentes idéntico a Cs-Karma: solo embeds:{ SUB:[...], DUB:[...] }
        val embedEntries = ArrayList<EmbedSource>(16)
        val seenEmbedKeys = HashSet<String>(16)

        for (script in doc.select("script")) {
            val content = script.data()
            if (!content.contains("embeds")) continue
            val embedsBlock = extractBalancedSlice(content, SCRIPT_EMBEDS_START_REGEX, '{', '}') ?: continue
            for ((arrayRegex, audioTag) in listOf(
                SCRIPT_SUB_ARRAY_START_REGEX to AUDIO_SUB,
                SCRIPT_DUB_ARRAY_START_REGEX to AUDIO_DUB
            )) {
                val slice = extractBalancedSlice(embedsBlock, arrayRegex, '[', ']') ?: continue
                for (match in EMBED_PAIR_REGEX.findAll(slice)) {
                    val server = match.groupValues[1].trim()
                    var rawUrl = match.groupValues[2].replace("\\/", "/").trim()
                    if (rawUrl.startsWith("//")) rawUrl = "https:$rawUrl"
                    val fixedUrl = fixUrlNull(rawUrl) ?: continue
                    if (seenEmbedKeys.add("$audioTag|$fixedUrl")) {
                        embedEntries.add(EmbedSource(fixedUrl, server, audioTag, embedEntries.size))
                    }
                }
            }
            if (embedEntries.isNotEmpty()) break
        }

        if (embedEntries.isEmpty()) return false

        val collectedByEmbed = embedEntries.amap { embed ->
            val rawLinks = Collections.synchronizedList(ArrayList<ExtractorLink>(4))
            val displayName = if (embed.server.isNotBlank()) "${embed.server} - ${embed.audio}" else embed.audio

            runCatching {
                loadExtractor(embed.url, "$mainUrl/", subtitleCallback) { link ->
                    if (link.url.isNotBlank() && (link.url.startsWith("http://") || link.url.startsWith("https://"))) {
                        rawLinks.add(link)
                    }
                }
            }

            val expanded = ArrayList<ExtractorLink>(rawLinks.size)
            for (link in rawLinks) {
                val labeled = ExtractorLink(
                    source = embed.server.ifBlank { link.source },
                    name = displayName,
                    url = link.url,
                    referer = link.referer,
                    quality = link.quality,
                    headers = link.headers,
                    extractorData = link.extractorData,
                    type = link.type,
                    audioTracks = link.audioTracks
                )
                expanded.addAll(expandM3u8IfMaster(labeled))
            }

            val hasSub1080 = expanded.any { it.quality < Qualities.P1080.value }
            val perEmbedFiltered = if (hasSub1080) {
                expanded.filter { it.quality < Qualities.P1080.value }
                    .sortedByDescending { it.quality }
            } else {
                expanded
            }
            embed.ordinal to perEmbedFiltered
        }

        val allLinks = collectedByEmbed
            .sortedBy { it.first }
            .flatMap { it.second }

        // Optimización global anti-lag en TV Android 7: si hay enlaces <1080p disponibles,
        // descartar fuentes de >=1080p para que Cloudstream nunca elija 1080p por defecto.
        val hasAnySmoothQuality = allLinks.any { it.quality < Qualities.P1080.value }
        val finalLinks = if (hasAnySmoothQuality) {
            allLinks.filter { it.quality < Qualities.P1080.value }
        } else {
            allLinks
        }

        finalLinks.forEach(callback)
        return finalLinks.isNotEmpty()
    }

    private suspend fun expandM3u8IfMaster(link: ExtractorLink): List<ExtractorLink> {
        if (link.type != ExtractorLinkType.M3U8) return listOf(link)
        if (link.quality != Qualities.Unknown.value && link.quality < Qualities.P1080.value) {
            return listOf(link)
        }
        return try {
            val reqHeaders = HashMap<String, String>(link.headers.size + 1).apply {
                putAll(link.headers)
                if (link.referer.isNotBlank() && keys.none { it.equals("Referer", ignoreCase = true) }) {
                    put("Referer", link.referer)
                }
            }
            val body = app.get(link.url, headers = reqHeaders, timeout = 5L).text
            if (!body.contains("#EXT-X-STREAM-INF", ignoreCase = true)) return listOf(link)
            // Si el HLS tiene pista de audio separada (#EXT-X-MEDIA:TYPE=AUDIO), mantener master original
            if (body.contains("TYPE=AUDIO", ignoreCase = true)) return listOf(link)

            val lines = body.lines()
            val variants = ArrayList<Pair<Int, String>>(4)
            var pendingQuality: Int? = null
            for (rawLine in lines) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                    val height = M3U8_RES_REGEX.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
                        ?: M3U8_NAME_RES_REGEX.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    pendingQuality = mapHeightToQuality(height)
                } else if (!line.startsWith("#") && pendingQuality != null) {
                    val resolvedUrl = runCatching { URI(link.url).resolve(line).toString() }.getOrNull() ?: line
                    variants.add(pendingQuality to resolvedUrl)
                    pendingQuality = null
                }
            }
            if (variants.isEmpty()) return listOf(link)

            val smoothVariants = variants.filter { it.first < Qualities.P1080.value }
            val chosen = (if (smoothVariants.isNotEmpty()) smoothVariants else variants)
                .distinctBy { it.second }
                .sortedByDescending { it.first }

            chosen.map { (q, variantUrl) ->
                ExtractorLink(
                    source = link.source,
                    name = link.name,
                    url = variantUrl,
                    referer = link.referer,
                    quality = q,
                    headers = link.headers,
                    extractorData = link.extractorData,
                    type = ExtractorLinkType.M3U8,
                    audioTracks = link.audioTracks
                )
            }
        } catch (_: Exception) {
            listOf(link)
        }
    }

    private fun mapHeightToQuality(height: Int?): Int = when {
        height == null -> Qualities.Unknown.value
        height >= 2160 -> Qualities.P2160.value
        height >= 1440 -> Qualities.P1440.value
        height >= 1080 -> Qualities.P1080.value
        height >= 720 -> Qualities.P720.value
        height >= 480 -> Qualities.P480.value
        height >= 360 -> Qualities.P360.value
        height >= 240 -> Qualities.P240.value
        else -> Qualities.P144.value
    }

    private fun extractBalancedSlice(
        scriptData: String,
        startRegex: Regex,
        openChar: Char,
        closeChar: Char
    ): String? {
        val startMatch = startRegex.find(scriptData) ?: return null
        val openIndex = startMatch.range.last
        var depth = 0
        var inString = false
        var stringChar = '\u0000'
        var escaped = false
        for (i in openIndex until scriptData.length) {
            val ch = scriptData[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (inString) {
                if (ch == '\\') {
                    escaped = true
                } else if (ch == stringChar) {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"', '\'' -> {
                    inString = true
                    stringChar = ch
                }
                openChar -> depth++
                closeChar -> {
                    depth--
                    if (depth == 0) {
                        return scriptData.substring(openIndex, i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun parseUtcDateToUnixSeconds(dateStr: String): Long? {
        return try {
            val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val parsed = sdf.parse(dateStr) ?: return null
            (parsed.time / 1000L) + 43_200L // mediodía UTC aproximado si no hay hora exacta
        } catch (e: Exception) {
            null
        }
    }

    // Sinopsis de AniList limpia: elimina spoilers y colapsa espacios antes de mostrarla
    private fun cleanAniListHtml(html: String?): String? {
        if (html.isNullOrBlank()) return null
        val doc = Jsoup.parse(html)
        doc.select("span.spoiler").remove()
        return doc.text().replace(Regex("\\s+"), " ").trim().takeIf { it.isNotBlank() }
    }
}

// Fuente candidata extraída del payload embeds: URL, nombre del servidor del sitio y etiqueta de audio.
private data class EmbedSource(
    val url: String,
    val server: String,
    val audio: String,
    val ordinal: Int
)
