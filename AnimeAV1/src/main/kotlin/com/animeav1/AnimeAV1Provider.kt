package com.animeav1

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Collections
import java.util.Locale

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

    // Timeouts y carga secuencial pensados para televisores y equipos lentos
    override val getMainPageTimeoutMs = 30_000L
    override val searchTimeoutMs = 20_000L
    override val quickSearchTimeoutMs = 12_000L
    override val loadTimeoutMs = 20_000L
    override val loadLinksTimeoutMs = 20_000L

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
        private val PAGE_NUMBER_REGEX = Regex("""[?&]page=(\d+)""")
        private val SCRIPT_EPISODES_START_REGEX = Regex("""episodes\s*:\s*\[""")
        private val SCRIPT_EMBEDS_START_REGEX = Regex("""embeds\s*:\s*\{""")
        private val SCRIPT_SUB_ARRAY_START_REGEX = Regex("""SUB\s*:\s*\[""")
        private val SCRIPT_DUB_ARRAY_START_REGEX = Regex("""DUB\s*:\s*\[""")
        // Par de servidor + URL dentro de cada entrada de embeds: {server:"Voe",url:"https://…"}
        private val EMBED_PAIR_REGEX =
            Regex("""server\s*:\s*"([^"]*)"\s*,\s*url\s*:\s*"([^"]+)"""")
        private const val AUDIO_SUB = "SUB"
        private const val AUDIO_DUB = "DUB"
        private val SCRIPT_EPISODE_NUMBER_REGEX = Regex("""number\s*:\s*"?(\d+(?:\.\d+)?)"?""")
        private val SCRIPT_STATUS_REGEX = Regex("""status\s*:\s*(\d+)"""")
        private val SCRIPT_CATEGORY_SLUG_REGEX = Regex("""category\s*:\s*\{[^}]*slug\s*:\s*"([^"]+)"""")
        private val SCRIPT_MEDIA_ID_REGEX = Regex("""media\s*:\s*\{\s*id\s*:\s*(\d+)"""")
        private val SCRIPT_START_DATE_REGEX = Regex("""startDate\s*:\s*"(\d{4}-\d{2}-\d{2})"""")
        private val SEASON_TITLE_REGEX = Regex("""\s*\(?temporada.*?\)?""", RegexOption.IGNORE_CASE)
        private val TITLE_PREFIX_REGEX = Regex("""^(?:Portada|Póster)\s+de\s+""", RegexOption.IGNORE_CASE)
        private val QUALIFIER_REGEX = Regex(
            """\s*(?:\([^)]*(?:temporada|season|part|cour)[^)]*\)|\b(?:season|part|cour)\s*\d+\b|\b\d+(?:st|nd|rd|th)\s+season\b)\s*$""",
            RegexOption.IGNORE_CASE
        )
        private val TRAILING_YEAR_REGEX = Regex("""\s*\((?:19|20)\d{2}\)\s*$""")

        private const val MAX_QUICK_SEARCH_RESULTS = 10
        private const val ANILIST_TTL_MS = 24 * 60 * 60 * 1000L
        private const val ANILIST_CACHE_MAX = 300

        // Caché de AniList por título normalizado: (momento de la consulta, datos)
        private val aniListCache = HashMap<String, Pair<Long, AniListMeta>>()

        private fun isExcludedServer(server: String, url: String): Boolean {
            val s = server.lowercase(Locale.ROOT)
            val u = url.lowercase(Locale.ROOT)
            return s.contains("vidhide") ||
                u.contains("ryderjet.") ||
                u.contains("vidhide.") ||
                u.contains("callistanise.") ||
                u.contains("dhtpre.") ||
                u.contains("peytonepre.") ||
                u.contains("smoothpre.")
        }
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
        val doc: Document
        val items: List<SearchResponse>
        val nextPage: Int

        if (request.data.startsWith("macro:")) {
            val slugs = request.data.removePrefix("macro:").split(",").filter { it.isNotBlank() }
            if (slugs.isEmpty()) {
                return newHomePageResponse(HomePageList(request.name, emptyList(), false), false)
            }
            // 1 petición por página rotando los subgéneros del grupo para no saturar la TV
            val slug = slugs[(page - 1) % slugs.size]
            val sitePage = ((page - 1) / slugs.size) + 1
            doc = fetchDoc("$mainUrl/catalogo?genre=$slug&order=popular&page=$sitePage", 25L)
                ?: return newHomePageResponse(HomePageList(request.name, emptyList(), false), false)
            items = parseCatalogCards(doc.select("div.grid article, article.group\\/item"))
            nextPage = sitePage + 1
        } else {
            doc = fetchDoc("${request.data}$page", 25L)
                ?: return newHomePageResponse(HomePageList(request.name, emptyList(), false), false)
            val defaultType = when {
                request.data.contains("pelicula") -> TvType.AnimeMovie
                request.data.contains("ova") -> TvType.OVA
                else -> TvType.Anime
            }
            items = parseCatalogCards(doc.select("div.grid article, article.group\\/item"), defaultType)
            nextPage = page + 1
        }

        return newHomePageResponse(
            list = HomePageList(
                name = request.name,
                list = items,
                isHorizontalImages = request.horizontalImages
            ),
            hasNext = items.isNotEmpty() && hasPageLink(doc, nextPage)
        )
    }

    private fun hasPageLink(doc: Document, nextPage: Int): Boolean {
        return doc.select("a[href*=page=]").any { link ->
            PAGE_NUMBER_REGEX.find(link.attr("href"))?.groupValues?.getOrNull(1)?.toIntOrNull() == nextPage
        }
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
        val doc = fetchDoc("$mainUrl/catalogo?search=$encoded", 12L) ?: return emptyList()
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
        val doc = fetchDoc("$mainUrl/catalogo?search=$encoded", 20L) ?: return emptyList()
        return parseCatalogCards(doc.select("div.grid article, article.group\\/item"))
    }

    // Integración ligera con AniList GraphQL para portadas HD, banners, sinopsis y próximo episodio en emisión.
    // @Serializable deja que parsedSafe use kotlinx en vez de Jackson.
    @Serializable
    data class AniListTitle(val romaji: String? = null, val english: String? = null)
    @Serializable
    data class AniListDate(val year: Int? = null)
    @Serializable
    data class AniListCover(val extraLarge: String? = null, val large: String? = null)
    @Serializable
    data class AniListNextAiring(
        val airingAt: Long? = null,
        val timeUntilAiring: Long? = null,
        val episode: Int? = null
    )
    @Serializable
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
    @Serializable
    data class AniListData(@SerialName("Media") val media: AniListMedia? = null)
    @Serializable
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
            var res: AniListResponse? = null
            for (attempt in 0..1) {
                res = runCatching {
                    app.post("https://graphql.anilist.co", json = payload, timeout = 8L).parsedSafe<AniListResponse>()
                }.getOrNull()
                if (res?.data?.media != null) break
                if (attempt == 0) delay(300)
            }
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
        val cleanTitle = title.replace(SEASON_TITLE_REGEX, "").trim().replace(TITLE_PREFIX_REGEX, "")
        if (cleanTitle.isEmpty()) return null
        val key = cleanTitle.lowercase(Locale.ROOT)
        val now = System.currentTimeMillis()
        synchronized(aniListCache) {
            aniListCache[key]?.let { (savedAt, meta) ->
                if (now - savedAt < ANILIST_TTL_MS) return meta
            }
        }
        val meta = searchAniList(cleanTitle) ?: searchAniList(stripQualifiers(cleanTitle))
        if (meta != null) {
            synchronized(aniListCache) {
                if (aniListCache.size >= ANILIST_CACHE_MAX) aniListCache.clear()
                aniListCache[key] = now to meta
            }
        }
        return meta
    }

    private fun stripQualifiers(title: String): String {
        var clean = title
        clean = clean.replace(QUALIFIER_REGEX, "")
        clean = clean.replace(TRAILING_YEAR_REGEX, "")
        return clean.replace(Regex("""\s+"""), " ").trim()
    }

    private suspend fun searchAniList(title: String): AniListMeta? {
        if (title.isBlank()) return null
        val detailFields =
            "title { romaji english } coverImage { extraLarge large } bannerImage description " +
                "averageScore duration startDate { year } " +
                "nextAiringEpisode { airingAt timeUntilAiring episode }"
        return queryAniList(
            query = "query (\$search: String) { Media(search: \$search, type: ANIME) { id $detailFields } }",
            variables = mapOf("search" to title)
        )
    }

    override suspend fun load(url: String): LoadResponse? {
        val afterMedia = url.substringAfter("media/", "")
        val requestUrl = if (afterMedia.contains("/")) url.substringBeforeLast("/") else url
        val cleanBaseUrl = requestUrl.substringBefore('?').substringBefore('#').trimEnd('/')

        // 1. Datos estructurados del sitio (SvelteKit). Si falla, se usa el HTML.
        val site = fetchSiteMedia(cleanBaseUrl) ?: parseHtmlMedia(cleanBaseUrl) ?: return null

        // 2. AniList: portadas HD, banner, sinopsis, puntuación y próximo episodio
        val aniListMeta = fetchAniListMetadata(site.title)
        val nowSeconds = System.currentTimeMillis() / 1000L
        val resolvedNextAiring = if (site.status != ShowStatus.Completed) {
            aniListMeta?.nextAiring?.takeIf { it.unixTime > nowSeconds }
        } else {
            null
        }
        val finalPoster = aniListMeta?.posterUrl ?: site.poster
        val finalBanner = aniListMeta?.bannerUrl ?: site.banner ?: site.poster
        val finalPlot = cleanAniListHtml(aniListMeta?.description) ?: site.plot
        val englishTitle = aniListMeta?.englishTitle?.trim()?.takeIf { it.isNotBlank() } ?: site.englishTitle
        val romajiTitle = aniListMeta?.romajiTitle?.trim()?.takeIf { it.isNotBlank() }
        val displayTitle = romajiTitle ?: site.title

        return newAnimeLoadResponse(displayTitle, requestUrl, site.type) {
            this.posterUrl = finalPoster
            this.backgroundPosterUrl = finalBanner
            this.plot = finalPlot
            this.tags = site.tags
            this.showStatus = site.status
            this.nextAiring = resolvedNextAiring
            this.year = aniListMeta?.year ?: site.year
            this.duration = aniListMeta?.duration
            this.score = aniListMeta?.score?.let { Score.from100(it) }
            this.engName = englishTitle
            this.japName = site.japTitle ?: romajiTitle ?: site.title
            if (site.recommendations.isNotEmpty()) {
                this.recommendations = site.recommendations
            }
            // El sitio no separa URLs por audio: el doblaje se expone como fuente "Servidor · DUB".
            addEpisodes(DubStatus.Subbed, site.episodes)
        }
    }

    private suspend fun fetchSiteMedia(mediaUrl: String): SiteMedia? {
        val root = fetchSiteData("$mediaUrl/__data.json") ?: return null
        val media = root.optJSONObject("media") ?: return null
        val title = media.stringValue("title") ?: return null
        val id = media.optInt("id", -1).takeIf { it > 0 }
        val aka = media.optJSONObject("aka")
        val categorySlug = media.optJSONObject("category")?.stringValue("slug")?.lowercase(Locale.ROOT)
        val tvType = when (categorySlug) {
            "pelicula" -> TvType.AnimeMovie
            "ova" -> TvType.OVA
            else -> TvType.Anime
        }
        val status = when (media.optInt("status", -1)) {
            0 -> ShowStatus.Completed
            2 -> ShowStatus.Ongoing
            else -> null
        }
        val startDate = media.stringValue("startDate")
        val year = startDate?.take(4)?.toIntOrNull()

        val cover = media.stringValue("poster") ?: media.stringValue("backdrop")
            ?: id?.let { "https://cdn.animeav1.com/covers/$it.jpg" }
        val banner = media.stringValue("backdrop")
            ?: id?.let { "https://cdn.animeav1.com/backdrops/$it.jpg" }

        val episodes = ArrayList<Episode>(64)
        val seenEpisodes = HashSet<String>(64)
        val episodesArray = media.optJSONArray("episodes")
        if (episodesArray != null) {
            for (i in 0 until episodesArray.length()) {
                val ep = episodesArray.optJSONObject(i) ?: continue
                val rawNum = numberToString(ep.opt("number")) ?: continue
                val sortNum = rawNum.toDoubleOrNull() ?: continue
                val epHref = "$mediaUrl/$rawNum"
                if (!seenEpisodes.add(epHref)) continue
                val thumb = id?.let { "https://cdn.animeav1.com/screenshots/$it/$rawNum.jpg" }
                episodes.add(
                    newEpisode(epHref) {
                        this.name = "Episode $rawNum"
                        this.episode = sortNum.toInt()
                        this.description = ""
                        this.posterUrl = thumb
                    }
                )
            }
        }

        val recommendations = ArrayList<SearchResponse>(12)
        val seenRecs = HashSet<String>(12)
        val relations = media.optJSONArray("relations")
        if (relations != null) {
            for (i in 0 until relations.length()) {
                val destination = relations.optJSONObject(i)?.optJSONObject("destination") ?: continue
                val slug = destination.stringValue("slug") ?: continue
                val recTitle = destination.stringValue("title") ?: continue
                val recUrl = "$mainUrl/media/$slug"
                if (!seenRecs.add(recUrl)) continue
                val destId = destination.optInt("id", -1).takeIf { it > 0 }
                recommendations.add(
                    newAnimeSearchResponse(recTitle, recUrl, TvType.Anime) {
                        this.posterUrl = destId?.let { "https://cdn.animeav1.com/covers/$it.jpg" }
                    }
                )
            }
        }

        return SiteMedia(
            title = title,
            englishTitle = aka?.stringValue("en-us"),
            japTitle = aka?.stringValue("ja-jp"),
            poster = cover,
            banner = banner,
            plot = media.stringValue("synopsis")?.let { cleanText(it) },
            tags = parseTags(media.optJSONArray("genres")),
            status = status,
            type = tvType,
            year = year,
            episodes = episodes,
            recommendations = recommendations
        )
    }

    private fun parseTags(genres: JSONArray?): List<String> {
        if (genres == null) return emptyList()
        val tags = ArrayList<String>(12)
        for (i in 0 until genres.length()) {
            val name = genres.optJSONObject(i)?.stringValue("name") ?: continue
            if (!tags.contains(name)) tags.add(name)
        }
        return tags
    }

    // Respaldo: lee el mismo HTML de antes si el JSON del sitio no responde.
    private suspend fun parseHtmlMedia(mediaUrl: String): SiteMedia? {
        val doc = fetchDoc(mediaUrl, 15L) ?: return null
        val title = doc.selectFirst("h1")?.text()?.trim() ?: return null

        // Mismo regex que usa la lista de episodios: no depende de un literal exacto del sitio.
        val svelteData = doc.select("script")
            .firstOrNull { SCRIPT_EPISODES_START_REGEX.containsMatchIn(it.data()) }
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
        val mediaId = SCRIPT_MEDIA_ID_REGEX.find(svelteData)?.groupValues?.getOrNull(1)
        val startDateStr = SCRIPT_START_DATE_REGEX.find(svelteData)?.groupValues?.getOrNull(1)
        val scriptYear = startDateStr?.substringBefore("-")?.toIntOrNull()

        val domEpisodeThumbs = HashMap<String, String>(50)
        for (epCard in doc.select("section:has(h2:contains(Episodios)) article")) {
            val epHref = fixUrlNull(epCard.selectFirst("a[href*=/media/]")?.attr("href"))
                ?.substringBefore('?')?.substringBefore('#')?.trimEnd('/') ?: continue
            val thumb = fixUrlNull(epCard.selectFirst("img")?.attr("src")) ?: continue
            domEpisodeThumbs[epHref] = thumb
        }

        val seenEpisodes = HashSet<String>(64)
        val sortableEpisodes = ArrayList<Pair<Double, Episode>>(64)

        // 1. Lista completa desde el payload embebido en <script> (evita el límite de 50 del DOM)
        for (script in doc.select("script")) {
            val scriptData = script.data()
            if (!scriptData.contains("episodes")) continue
            val epSlice = extractBalancedSlice(scriptData, SCRIPT_EPISODES_START_REGEX, '[', ']') ?: continue
            for (match in SCRIPT_EPISODE_NUMBER_REGEX.findAll(epSlice)) {
                val rawNum = match.groupValues[1]
                val sortNum = rawNum.toDoubleOrNull() ?: continue
                val epHref = "$mediaUrl/$rawNum"
                if (!seenEpisodes.add(epHref)) continue
                val thumbUrl = domEpisodeThumbs[epHref]
                    ?: mediaId?.let { "https://cdn.animeav1.com/screenshots/$it/$rawNum.jpg" }
                sortableEpisodes.add(
                    sortNum to newEpisode(epHref) {
                        // "Episode N" bloquea que Kitsu sobrescriba con títulos en inglés.
                        this.name = "Episode $rawNum"
                        this.episode = sortNum.toInt()
                        this.description = ""
                        this.posterUrl = thumbUrl
                    }
                )
            }
            if (sortableEpisodes.isNotEmpty()) break
        }

        // 2. Enlaces del DOM, sin duplicar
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
                    this.name = "Episode ${rawNum ?: resolvedEp}"
                    this.episode = resolvedEp
                    this.description = ""
                    this.posterUrl = thumbUrl
                }
            )
        }

        sortableEpisodes.sortBy { it.first }
        val episodes = sortableEpisodes.map { it.second }

        val recommendations = ArrayList<SearchResponse>(12)
        val seenRecs = HashSet<String>(16)
        for (relEl in doc.select("section:has(h2:contains(Relacionados)) article")) {
            val recItem = relEl.toSearchResult() ?: continue
            val cleanRecUrl = recItem.url.substringBefore('?').substringBefore('#').trimEnd('/')
            if (cleanRecUrl == mediaUrl || EPISODE_URL_NUM_REGEX.containsMatchIn(cleanRecUrl)) continue
            if (seenRecs.add(cleanRecUrl)) recommendations.add(recItem)
        }

        val poster = fixUrlNull(doc.selectFirst("meta[property=og:image]")?.attr("content"))
            ?: fixUrlNull(doc.selectFirst("img.poster, main img")?.attr("src"))
        val description = doc.selectFirst("p.synopsis, .description, main p")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim()
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.trim()
        val tags = doc.select("a[href*=genre], a[href*=genero], a[href*=categoria], .genres a")
            .mapNotNull { it.text().trim().takeIf(String::isNotBlank) }
            .distinct()

        return SiteMedia(
            title = title,
            englishTitle = null,
            japTitle = null,
            poster = poster,
            banner = poster,
            plot = description,
            tags = tags,
            status = showStatus,
            type = tvType,
            year = scriptYear,
            episodes = episodes,
            recommendations = recommendations
        )
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val episodeUrl = data.substringBefore('?').substringBefore('#').trimEnd('/')
        val embedEntries = fetchEmbeds(episodeUrl)
        if (embedEntries.isEmpty()) return false

        // Máximo 6 extractores a la vez para proteger televisores y equipos de pocos recursos.
        val extractorLimit = Semaphore(6)
        val collectedByEmbed = embedEntries.amap { embed ->
            val rawLinks = Collections.synchronizedList(ArrayList<ExtractorLink>(4))
            val displayName = if (embed.server.isNotBlank()) "${embed.server} - ${embed.audio}" else embed.audio

            extractorLimit.withPermit {
                runCatching {
                    loadExtractor(embed.url, "$mainUrl/", subtitleCallback) { link ->
                        if (link.url.isNotBlank() && (link.url.startsWith("http://") || link.url.startsWith("https://"))) {
                            rawLinks.add(
                                ExtractorLink(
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
                            )
                        }
                    }
                }
            }
            embed.ordinal to rawLinks.toList()
        }

        // Mejor calidad primero; los enlaces sin calidad conocida van al final.
        val finalLinks = collectedByEmbed
            .sortedBy { it.first }
            .flatMap { it.second }
            .sortedWith(compareByDescending<ExtractorLink> { it.quality }.thenBy { it.name })

        finalLinks.forEach(callback)
        return finalLinks.isNotEmpty()
    }

    private suspend fun fetchEmbeds(episodeUrl: String): List<EmbedSource> {
        val root = fetchSiteData("$episodeUrl/__data.json")
        val embeds = root?.optJSONObject("embeds")
        val entries = ArrayList<EmbedSource>(16)
        val seen = HashSet<String>(16)
        if (embeds != null) {
            for ((audio, key) in listOf(AUDIO_SUB to "SUB", AUDIO_DUB to "DUB")) {
                val array = embeds.optJSONArray(key) ?: continue
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val server = item.stringValue("server").orEmpty()
                    var rawUrl = item.stringValue("url") ?: continue
                    if (rawUrl.startsWith("//")) rawUrl = "https:$rawUrl"
                    val fixedUrl = fixUrlNull(rawUrl) ?: continue
                    if (isExcludedServer(server, fixedUrl)) continue
                    if (seen.add("$audio|$fixedUrl")) entries.add(EmbedSource(fixedUrl, server, audio, entries.size))
                }
            }
        }
        if (entries.isNotEmpty()) return entries

        // Respaldo HTML
        val doc = fetchDoc(episodeUrl, 20L) ?: return emptyList()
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
                    if (isExcludedServer(server, fixedUrl)) continue
                    if (seen.add("$audioTag|$fixedUrl")) {
                        entries.add(EmbedSource(fixedUrl, server, audioTag, entries.size))
                    }
                }
            }
            if (entries.isNotEmpty()) break
        }
        return entries
    }

    private suspend fun fetchDoc(url: String, timeout: Long): Document? {
        repeat(2) { attempt ->
            val doc = runCatching { app.get(url, headers = HEADERS, timeout = timeout).document }.getOrNull()
            if (doc != null) return doc
            if (attempt == 0) delay(400)
        }
        return null
    }

    private suspend fun fetchSiteData(url: String): JSONObject? {
        repeat(2) { attempt ->
            val raw = runCatching { app.get(url, headers = HEADERS, timeout = 15L).text }.getOrNull()
            val parsed = raw?.let { resolveSiteData(it) }
            if (parsed != null) return parsed
            if (attempt == 0) delay(400)
        }
        return null
    }

    /**
     * El sitio es SvelteKit: `__data.json` guarda los valores en una lista plana y cada número
     * dentro de un objeto o lista es un índice a esa lista. Aquí se resuelven esas referencias.
     */
    private fun resolveSiteData(raw: String): JSONObject? {
        return try {
            val nodes = JSONObject(raw).optJSONArray("nodes") ?: return null
            for (i in 0 until nodes.length()) {
                val data = nodes.optJSONObject(i)?.optJSONArray("data") ?: continue
                val first = data.opt(0) as? JSONObject ?: continue
                val resolved = resolveObject(data, first)
                if (resolved.has("media")) return resolved
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    private fun resolveObject(data: JSONArray, source: JSONObject): JSONObject {
        val out = JSONObject()
        val keys = source.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            out.put(key, resolveReference(data, source.opt(key)) ?: JSONObject.NULL)
        }
        return out
    }

    private fun resolveReference(data: JSONArray, value: Any?): Any? {
        return when (value) {
            is Int -> if (value < 0) null else resolveValue(data, data.opt(value))
            is Long -> if (value < 0 || value > Int.MAX_VALUE) null else resolveValue(data, data.opt(value.toInt()))
            is JSONObject -> resolveObject(data, value)
            is JSONArray -> {
                val out = JSONArray()
                for (i in 0 until value.length()) {
                    out.put(resolveReference(data, value.opt(i)) ?: JSONObject.NULL)
                }
                out
            }
            else -> value
        }
    }

    private fun resolveValue(data: JSONArray, value: Any?): Any? {
        return when (value) {
            is JSONObject -> resolveObject(data, value)
            is JSONArray -> {
                val out = JSONArray()
                for (i in 0 until value.length()) {
                    out.put(resolveReference(data, value.opt(i)) ?: JSONObject.NULL)
                }
                out
            }
            else -> value
        }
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

    private fun cleanText(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return text.replace(Regex("""\s+"""), " ").trim().takeIf { it.isNotBlank() }
    }

    // Sinopsis de AniList limpia: elimina spoilers y colapsa espacios antes de mostrarla
    private fun cleanAniListHtml(html: String?): String? {
        if (html.isNullOrBlank()) return null
        val doc = Jsoup.parse(html)
        doc.select("span.spoiler").remove()
        return doc.text().replace(Regex("""\s+"""), " ").trim().takeIf { it.isNotBlank() }
    }
}

// Datos normalizados de una ficha, vengan del JSON del sitio o del HTML.
private data class SiteMedia(
    val title: String,
    val englishTitle: String?,
    val japTitle: String?,
    val poster: String?,
    val banner: String?,
    val plot: String?,
    val tags: List<String>,
    val status: ShowStatus?,
    val type: TvType,
    val year: Int?,
    val episodes: List<Episode>,
    val recommendations: List<SearchResponse>
)

// Fuente candidata extraída de embeds: URL, nombre del servidor del sitio y etiqueta de audio.
private data class EmbedSource(
    val url: String,
    val server: String,
    val audio: String,
    val ordinal: Int
)

private fun JSONObject.stringValue(key: String): String? {
    val value = opt(key)
    return if (value is String && value.isNotBlank()) value else null
}

private fun numberToString(value: Any?): String? {
    return when (value) {
        is Int -> value.toString()
        is Long -> value.toString()
        is Double -> if (value == value.toInt().toDouble()) value.toInt().toString() else value.toString()
        is String -> value
        else -> null
    }
}
