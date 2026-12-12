package com.example.librarysync.data

import com.example.librarysync.domain.model.Game
import com.example.librarysync.domain.model.GamePlatform
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class EaSessionExpiredException :
    Exception("Your EA session has expired. Sign in to EA again to refresh the library.")

data class EaIdentity(
    val pid: String,
    val personaId: String,
    val eaId: String,
)

/**
 * Reads an EA account's library.
 *
 * The endpoints the old Origin integrations used are gone: api1.origin.com answers every path with
 * 404 and the words "Origin has shut down." What EA serves now is one GraphQL endpoint, the same
 * one the current open-source EA integration speaks to:
 *
 *  - https://service-aggregation-layer.juno.ea.com/graphql
 *  - headers: Authorization: Bearer <token>, x-client-id: EAX-JUNO-CLIENT, referer: https://pc.ea.com/
 *  - identity: query{me{player{pd psd displayName}}}
 *  - library:  me.ownedGameProducts
 *
 * The token is the one EA's own page handed over after sign-in. No client secret is involved
 * anywhere in this class, and the token never appears in a diagnostics line.
 */
class EaRepository(
    private val client: HttpClient = createPlatformHttpClient(),
) {
    /** What the last library fetch actually saw, for the settings card to show. */
    var lastSyncDiagnostics: String? = null
        private set

    data class Probe(val status: Int, val verdict: String)

    /** One call that answers whether a token is worth anything, for the card's verdict line. */
    suspend fun probeToken(token: String): Probe {
        if (token.isBlank()) return Probe(0, "no token to check")
        val response = runCatching { graphql(token, IDENTITY_QUERY) }.getOrElse { error ->
            return Probe(0, "EA's backend did not answer: " + (error.message ?: "unknown error"))
        }
        val body = response.bodyAsText()
        val status = response.status.value
        val verdict = when {
            status == 401 || status == 403 -> "EA refused the token (HTTP " + status + ")"
            status !in 200..299 -> "EA's backend answered HTTP " + status
            body.contains("\"player\"") -> "EA accepted the token"
            else -> "EA answered HTTP " + status + " without a player"
        }
        return Probe(status, verdict)
    }

    suspend fun fetchIdentity(token: String): Result<EaIdentity> = runCatching {
        val response = graphql(token, IDENTITY_QUERY)
        val body = response.bodyAsText()
        if (response.status.value == 401 || response.status.value == 403) throw EaSessionExpiredException()
        if (response.status.value !in 200..299) {
            throw Exception("EA answered HTTP " + response.status.value + " for the account")
        }
        val player = parsePlayer(body) ?: throw Exception("EA did not send a player back.")
        EaIdentity(pid = player.first, personaId = player.second, eaId = player.third)
    }

    suspend fun syncLibrary(
        session: com.example.librarysync.domain.model.EaSession,
        existingFavorites: Set<String>,
    ): Result<List<Game>> = runCatching {
        val token = session.accessToken.takeIf { it.isNotBlank() } ?: throw EaSessionExpiredException()
        val response = graphql(token, OWNED_GAMES_QUERY)
        val body = response.bodyAsText()
        if (response.status.value == 401 || response.status.value == 403) throw EaSessionExpiredException()
        if (response.status.value !in 200..299) {
            throw Exception("EA answered HTTP " + response.status.value + " for the library")
        }
        val items = parseOwnedGames(body)
        lastSyncDiagnostics = describeLibrary(response.status.value, items, body)
        // Playtime comes in one batched call for every slug, not one call per game.
        val slugs = items.map { it.slug }.filter { it.isNotBlank() }.distinct()
        val playtime = runCatching { fetchPlaytime(token, slugs) }.getOrDefault(emptyMap())
        // Covers are the game page's own og:image; a handful at a time so the sync stays quick.
        val covers = fetchCovers(items.map { it.slug }.filter { it.isNotBlank() }.distinct())
        items.mapNotNull { row ->
            row.toGame(existingFavorites, playtime[row.slug], covers[row.slug])
        }
    }

    /** One call for every game: me.recentGames(gameSlugs:[...]). */
    suspend fun fetchPlaytime(token: String, slugs: List<String>): Map<String, EaPlaytime> {
        if (slugs.isEmpty()) return emptyMap()
        val list = slugs.joinToString(",", "[", "]") { "\"" + it.replace("\"", "") + "\"" }
        val query = "query{me{recentGames(gameSlugs:" + list +
            "){items{gameSlug lastSessionEndDate totalPlayTimeSeconds}}}}"
        val response = graphql(token, query)
        if (response.status.value !in 200..299) return emptyMap()
        return parsePlaytime(response.bodyAsText())
    }

    /** The game page's own og:image, in small batches. */
    private suspend fun fetchCovers(slugs: List<String>): Map<String, String> {
        if (slugs.isEmpty()) return emptyMap()
        val found = mutableMapOf<String, String>()
        for (batch in slugs.take(MAX_COVERS).chunked(4)) {
            val results = coroutineScope {
                batch.map { slug ->
                    async { slug to runCatching { fetchCover(slug) }.getOrNull() }
                }.awaitAll()
            }
            for ((slug, url) in results) if (url != null) found[slug] = url
        }
        return found
    }

    suspend fun fetchCover(slug: String): String? {
        val response = client.get("https://www.ea.com/games/" + slug) {
            header("User-Agent", USER_AGENT)
            header("Accept", "text/html")
        }
        if (response.status.value !in 200..299) return null
        return parseCoverUrl(response.bodyAsText())
    }

    private suspend fun graphql(token: String, query: String): HttpResponse =
        client.get(GRAPHQL_URL + "?query=" + encode(query)) {
            header("Authorization", "Bearer " + token)
            header("x-client-id", CLIENT_ID)
            header("referer", "https://pc.ea.com/")
            header("Accept", "application/json")
            header("User-Agent", USER_AGENT)
        }

    companion object {
        const val GRAPHQL_URL = "https://service-aggregation-layer.juno.ea.com/graphql"
        const val CLIENT_ID = "EAX-JUNO-CLIENT"
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Mobile Safari/537.36"

        const val IDENTITY_QUERY = "query{me{player{pd psd displayName}}}"

        /** The owned-games query the current EA integration uses, trimmed to the fields we render. */
        const val OWNED_GAMES_QUERY =
            "query{me{ownedGameProducts(storefronts:[EA,STEAM,EPIC],locale:\"DEFAULT\"," +
                "paging:{limit:9999,next:null},productFound:true,orderBy:{field:NAME,direction:ASC}," +
                "downloadableOnly:false,entitlementEnabled:true,platforms:[PC]){items{" +
                "id:originOfferId status product{id name gameSlug " +
                "baseItem(availabilities:[VISIBLE]){title gameType}}}}}}"

        /** Percent-encodes a query for the URL, which is how this endpoint is called. */
        fun encode(value: String): String {
            val out = StringBuilder()
            for (ch in value) {
                when {
                    ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '.' || ch == '~' -> out.append(ch)
                    ch == ' ' -> out.append("%20")
                    else -> {
                        for (byte in ch.toString().encodeToByteArray()) {
                            out.append('%').append(HEX[(byte.toInt() shr 4) and 0xF])
                                .append(HEX[byte.toInt() and 0xF])
                        }
                    }
                }
            }
            return out.toString()
        }

        private const val HEX = "0123456789ABCDEF"

        /** pd, psd and displayName out of query{me{player{...}}}. */
        fun parsePlayer(body: String): Triple<String, String, String>? {
            val root = runCatching {
                Json { ignoreUnknownKeys = true; isLenient = true }.parseToJsonElement(body).jsonObject
            }.getOrNull() ?: return null
            val data = root["data"] as? JsonObject ?: return null
            val player = (data["me"] as? JsonObject)?.get("player") as? JsonObject ?: return null
            val pid = player.string("pd")
            val psd = player.string("psd")
            val name = player.string("displayName")
            if (pid.isBlank()) return null
            return Triple(pid, psd, name.ifBlank { "EA player" })
        }

        /** One row per owned game, from me.ownedGameProducts.items. */
        fun parseOwnedGames(body: String): List<EaOwnedGame> {
            val root = runCatching {
                Json { ignoreUnknownKeys = true; isLenient = true }.parseToJsonElement(body).jsonObject
            }.getOrNull() ?: return emptyList()
            val data = root["data"] as? JsonObject ?: return emptyList()
            val me = data["me"] as? JsonObject ?: return emptyList()
            val owned = me["ownedGameProducts"] as? JsonObject ?: return emptyList()
            val items = owned["items"] as? JsonArray ?: return emptyList()
            return items.mapNotNull { element ->
                val row = element as? JsonObject ?: return@mapNotNull null
                val product = row["product"] as? JsonObject
                val base = product?.get("baseItem") as? JsonObject
                val title = base?.string("title")?.takeIf { it.isNotBlank() }
                    ?: product?.string("name").orEmpty()
                val id = row.string("id").ifBlank { product?.string("id").orEmpty() }
                if (id.isBlank() && title.isBlank()) return@mapNotNull null
                EaOwnedGame(
                    id = id,
                    title = title.ifBlank { "EA game " + id },
                    slug = product?.string("gameSlug").orEmpty(),
                    status = row.string("status"),
                )
            }
        }

        const val MAX_COVERS = 40

        /** slug -> playtime minutes and last session, from me.recentGames.items. */
        fun parsePlaytime(body: String): Map<String, EaPlaytime> {
            val root = runCatching {
                Json { ignoreUnknownKeys = true; isLenient = true }.parseToJsonElement(body).jsonObject
            }.getOrNull() ?: return emptyMap()
            val data = root["data"] as? JsonObject ?: return emptyMap()
            val me = data["me"] as? JsonObject ?: return emptyMap()
            val recent = me["recentGames"] as? JsonObject ?: return emptyMap()
            val items = recent["items"] as? JsonArray ?: return emptyMap()
            val out = LinkedHashMap<String, EaPlaytime>()
            for (element in items) {
                val row = element as? JsonObject ?: continue
                val slug = row.string("gameSlug")
                if (slug.isBlank()) continue
                val seconds = row.string("totalPlayTimeSeconds").toLongOrNull() ?: continue
                out[slug] = EaPlaytime(
                    minutes = (seconds / 60).toInt(),
                    lastPlayedEpochSeconds = epochSeconds(row.string("lastSessionEndDate")),
                )
            }
            return out
        }

        /** The og:image the game's own page advertises. */
        fun parseCoverUrl(html: String): String? {
            val match = Regex("<meta[^>]*content=\"(https://[^\"]+)\"[^>]*property=\"og:image\"")
                .find(html) ?: return null
            return match.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
        }

        /** "2026-12-12T09:00:00Z" to epoch seconds, without pulling in a date library. */
        fun epochSeconds(iso: String): Long? {
            val trimmed = iso.trim()
            if (trimmed.length < 19) return null
            val year = trimmed.substring(0, 4).toIntOrNull() ?: return null
            val month = trimmed.substring(5, 7).toIntOrNull() ?: return null
            val day = trimmed.substring(8, 10).toIntOrNull() ?: return null
            val hour = trimmed.substring(11, 13).toIntOrNull() ?: return null
            val minute = trimmed.substring(14, 16).toIntOrNull() ?: return null
            val second = trimmed.substring(17, 19).toIntOrNull() ?: return null
            if (month !in 1..12 || day !in 1..31) return null
            val y = if (month <= 2) year - 1 else year
            val era = (if (y >= 0) y else y - 399) / 400
            val yoe = y - era * 400
            val mp = (month + 9) % 12
            val doy = (153 * mp + 2) / 5 + day - 1
            val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
            val days = era.toLong() * 146097L + doe - 719468L
            return days * 86400L + hour * 3600L + minute * 60L + second
        }

        /** Counts and field names only: never the token, never the whole payload. */
        fun describeLibrary(status: Int, items: List<EaOwnedGame>, body: String): String =
            "owned games HTTP " + status + ", items " + items.size +
                ", first: " + (items.firstOrNull()?.title ?: "none") +
                (if (body.contains("\"errors\"")) ", errors present" else "")

        private fun JsonObject.string(key: String): String =
            runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()
    }
}

data class EaPlaytime(
    val minutes: Int,
    val lastPlayedEpochSeconds: Long?,
)

data class EaOwnedGame(
    val id: String,
    val title: String,
    val slug: String,
    val status: String,
) {
    fun toGame(
        existingFavorites: Set<String>,
        playtime: EaPlaytime? = null,
        coverUrl: String? = null,
    ): Game? {
        if (title.isBlank()) return null
        val gameId = "ea-" + id
        return Game(
            id = gameId,
            title = title,
            platforms = listOf(GamePlatform.EA),
            playtimeMinutes = playtime?.minutes ?: 0,
            playtimeKnown = playtime != null,
            recentPlaytimeMinutes = 0,
            // A fact either way: EA reported it, or EA does not report it.
            lastPlayedLabel = if (playtime?.lastPlayedEpochSeconds != null) {
                "Played recently"
            } else {
                "Not reported by EA"
            },
            lastPlayedEpochOrder = playtime?.lastPlayedEpochSeconds ?: 0L,
            coverUrl = coverUrl,
            isFavorite = gameId in existingFavorites,
        )
    }
}
