package com.example.librarysync.data

import com.example.librarysync.domain.model.Game
import com.example.librarysync.domain.model.GamePlatform
import com.example.librarysync.domain.model.UbisoftSession
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class UbisoftSessionExpiredException :
    Exception("Your Ubisoft session has expired. Sign in to Ubisoft again to refresh the library.")

/** What came back from a Ubisoft sign-in attempt. */
sealed interface UbisoftSignInResult {
    data class Success(val session: UbisoftSession) : UbisoftSignInResult
    /** The account has two-step verification on; a code is needed to finish the sign-in. */
    data class TwoFactorRequired(
        val twoFactorTicket: String,
        val preference: String?,
    ) : UbisoftSignInResult
}

/**
 * Reads a Ubisoft Connect account's library.
 *
 * Ubisoft publishes no library API, so this uses the service Ubisoft's own clients use:
 *
 *  - session:  POST public-ubiservices.ubi.com/v3/profiles/sessions with the Connect client app id,
 *              answered with a ticket, a session id and (with rememberMe) a remember-me ticket.
 *              An account with two-step verification answers with a 2FA ticket instead, which is
 *              completed with the code the account holder receives.
 *  - library:  api-ubiservices.ubi.com entitlements for the owned space ids, then the Connect
 *              GraphQL GetOwnedGames for names and platforms.
 *  - playtime: the per-game statscard; 412 there means Ubisoft has no stats for that game.
 *  - last played: /v1/profiles/me/gamesplayed.
 *
 * The email and password are sent to Ubisoft once, over HTTPS, and not kept: only the tickets are.
 */
class UbisoftRepository(
    private val client: HttpClient = createPlatformHttpClient(),
) {
    var lastSyncDiagnostics: String? = null
        private set

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    @OptIn(ExperimentalEncodingApi::class)
    suspend fun signIn(email: String, password: String): Result<UbisoftSignInResult> = runCatching {
        val credentials = Base64.encode((email.trim() + ":" + password).encodeToByteArray())
        val response = client.post(SESSIONS_URL) {
            header("Authorization", "Basic $credentials")
            header("Ubi-AppId", APP_ID)
            header("Ubi-RequestedPlatformType", "uplay")
            header("Origin", "https://connect.ubisoft.com")
            header("Referer", "https://connect.ubisoft.com")
            header("User-Agent", USER_AGENT)
            contentType(ContentType.Application.Json)
            setBody("""{"rememberMe":true}""")
        }
        val body = response.bodyAsText()
        if (!response.status.isSuccess()) throw Exception(signInError(response.status.value, body))
        val root = parseObject(body) ?: throw Exception("Ubisoft sent a reply the app could not read.")
        val ticket = root.string("ticket")
        val twoFactorTicket = root.string("twoFactorAuthenticationTicket")
        if (ticket.isBlank()) {
            if (twoFactorTicket.isBlank()) throw Exception("Ubisoft did not return a session ticket.")
            return@runCatching UbisoftSignInResult.TwoFactorRequired(
                twoFactorTicket = twoFactorTicket,
                preference = root.string("codeCommunicationPreference").ifBlank { null },
            )
        }
        UbisoftSignInResult.Success(sessionFrom(root, ticket))
    }

    /** Finishes a sign-in for an account with two-step verification on. */
    suspend fun completeTwoFactor(twoFactorTicket: String, code: String): Result<UbisoftSession> =
        runCatching {
            val response = client.post(SESSIONS_URL) {
                header("Authorization", "Ubi_2fa_v1 t=$twoFactorTicket")
                header("Ubi-2facode", code.trim())
                header("Ubi-AppId", APP_ID)
                header("Ubi-RequestedPlatformType", "uplay")
                header("Origin", "https://connect.ubisoft.com")
                header("Referer", "https://connect.ubisoft.com")
                header("User-Agent", USER_AGENT)
                contentType(ContentType.Application.Json)
                setBody("""{"rememberMe":true,"trustedDevice":null}""")
            }
            val body = response.bodyAsText()
            if (!response.status.isSuccess()) {
                throw Exception(
                    if (response.status.value == 401 || response.status.value == 403) {
                        "Ubisoft did not accept that verification code."
                    } else {
                        "Ubisoft answered HTTP ${response.status.value} while checking the code."
                    },
                )
            }
            val root = parseObject(body) ?: throw Exception("Ubisoft sent a reply the app could not read.")
            val ticket = root.string("ticket")
            if (ticket.isBlank()) throw Exception("Ubisoft did not accept that verification code.")
            sessionFrom(root, ticket)
        }

    suspend fun syncLibrary(
        session: UbisoftSession,
        existingFavorites: Set<String>,
    ): Result<List<Game>> = runCatching {
        val entitlements = fetchEntitlements(session)
        val spaceIds = entitlements.map { it.spaceId }.filter { it.isNotBlank() }.distinct()
        val games = if (spaceIds.isEmpty()) emptyList() else fetchOwnedGames(session, spaceIds)
        val played = runCatching { fetchGamesPlayed(session) }.getOrDefault(emptyMap())
        playtimeNote = null
        refreshNote = null
        // Achievements come from the launcher's socket service, not HTTP. If it refuses, the rest
        // of the card is unaffected and the rows simply carry no achievement count.
        // The socket service drops an authenticate from a ticket it will not accept, and a
        // freshly signed ticket is what its own client sends. A refresh that fails changes
        // nothing: the existing sign-in is kept and the old ticket is used.
        val socketTicket = runCatching { refreshedTicket(session) }.getOrDefault(session.ticket)
        val achievementRead = runCatching {
            fetchUbisoftUnlockedAchievements(socketTicket, session.userId, games.map { it.spaceId })
        }.getOrDefault(UbisoftAchievementRead(steps = "call failed"))
        val unlockedAchievements = achievementRead.counts
        lastSyncDiagnostics = "entitlements " + entitlements.size +
            ", spaces " + spaceIds.size + ", games " + games.size +
            ", played " + played.size +
            ", achievements " + unlockedAchievements.size +
            " (" + achievementRead.steps + ")"

        val built = games.map { game ->
            val playtime = runCatching { fetchPlaytime(session, game.spaceId) }.getOrNull()
            val lastPlayed = played[game.spaceId]
            val gameId = "ubisoft-" + game.spaceId
            Game(
                id = gameId,
                title = game.name.ifBlank { "Ubisoft game " + game.spaceId },
                platforms = listOf(GamePlatform.UBISOFT),
                playtimeMinutes = playtime ?: 0,
                playtimeKnown = playtime != null,
                recentPlaytimeMinutes = 0,
                // Says what we hold, not what Ubisoft did or did not do: an empty slot that claims
                // "Ubisoft did not report this" is a claim about their side we cannot back.
                lastPlayedLabel = lastPlayed ?: "No playtime reported",
                lastPlayedEpochOrder = 0L,
                coverUrl = null,
                isFavorite = gameId in existingFavorites,
                unlockedAchievementsOverride = unlockedAchievements[game.spaceId],
            )
        }
        playtimeNote?.let { note -> lastSyncDiagnostics = lastSyncDiagnostics + "; " + note }
        refreshNote?.let { note -> lastSyncDiagnostics = lastSyncDiagnostics + "; " + note }
        built
    }

    private suspend fun fetchEntitlements(session: UbisoftSession): List<UbiEntitlement> {
        val response = client.get(
            "https://api-ubiservices.ubi.com/v1/profiles/me/global/ubiconnect/entitlement/api/entitlements",
        ) { sessionHeaders(session, "en-US") }
        val body = response.bodyAsText()
        if (response.status.value == 401 || response.status.value == 403) throw UbisoftSessionExpiredException()
        if (!response.status.isSuccess()) throw Exception("Ubisoft entitlements answered HTTP ${response.status.value}.")
        return parseEntitlements(body)
    }

    private suspend fun fetchOwnedGames(session: UbisoftSession, spaceIds: List<String>): List<UbiGame> {
        val payload = buildJsonObject {
            put("operationName", "GetOwnedGames")
            put(
                "variables",
                buildJsonObject {
                    put("spaceIds", JsonArray(spaceIds.map { JsonPrimitive(it) }))
                },
            )
            put(
                "query",
                "query GetOwnedGames(\$spaceIds: [String!]) { games(spaceIds: \$spaceIds) { id spaceId name platform { name } } }",
            )
        }
        val response = client.post("https://public-ubiservices.ubi.com/v1/profiles/me/uplay/graphql") {
            sessionHeaders(session, "en-US")
            contentType(ContentType.Application.Json)
            setBody(payload.toString())
        }
        val body = response.bodyAsText()
        if (response.status.value == 401 || response.status.value == 403) throw UbisoftSessionExpiredException()
        if (!response.status.isSuccess()) throw Exception("Ubisoft library answered HTTP ${response.status.value}.")
        return parseOwnedGames(body)
    }

    /**
     * A freshly signed session ticket, from the same endpoint Connect's own client uses. The
     * answer carries a new ticket and session id; if anything about it fails the caller keeps the
     * ticket it already had.
     */
    private suspend fun refreshedTicket(session: UbisoftSession): String {
        val response = client.put("https://public-ubiservices.ubi.com/v3/profiles/sessions") {
            sessionHeaders(session, "en-US")
            contentType(ContentType.Application.Json)
            setBody("{\"rememberMe\":true}")
        }
        val body = response.bodyAsText()
        if (!response.status.isSuccess()) {
            refreshNote = "refresh HTTP " + response.status.value + " kept old ticket"
            return session.ticket
        }
        val root = parseObject(body) ?: run {
            refreshNote = "refresh answered unparsable, kept old ticket"
            return session.ticket
        }
        val fresh = root.string("ticket")
        refreshNote = if (fresh.isBlank()) {
            "refresh gave no ticket, kept old"
        } else {
            "refreshed ticket " + fresh.length + " chars"
        }
        return fresh.ifBlank { session.ticket }
    }

    /** What the ticket refresh did, for the status line. */
    private var refreshNote: String? = null

    /**
     * Playtime in minutes, or null when Ubisoft says it has no stats for the game.
     *
     * The statscard is a profile endpoint, so the path carries the profile id, not the account id
     * (they are different ids, and the wrong one answers with an error rather than a number).
     * "me" is tried second because it is the same namespace and Ubisoft accepts it elsewhere.
     * Whatever came back is recorded once, so the card can say why there is no number instead of
     * showing a silent zero.
     */
    private suspend fun fetchPlaytime(session: UbisoftSession, spaceId: String): Int? {
        val ids = listOfNotNull(session.profileId.takeIf { it.isNotBlank() }, "me").distinct()
        for (id in ids) {
            val response = client.get(
                "https://public-ubiservices.ubi.com/v1/profiles/$id/statscard?spaceId=$spaceId",
            ) {
                sessionHeaders(session, "en-GB")
                header("Ubi-SpaceId", spaceId)
            }
            val body = response.bodyAsText()
            if (playtimeNote == null) {
                playtimeNote = "statscard " + response.status.value + " as " +
                    (if (id == "me") "me" else "profile") +
                    " fields " + describeFields(body) +
                    " stats [" + describeStats(body) + "]"
            }
            if (!response.status.isSuccess()) continue
            val minutes = parseStatscardMinutes(body) ?: parsePlaytimeMinutes(body)
            if (minutes != null) {
                statscardNote?.let { playtimeNote = playtimeNote + " (" + it + ")" }
                return minutes
            }
        }
        return null
    }

    /** The first level's field names, so a wrong shape is a named finding, not a guess. */
    private fun describeFields(body: String): String = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        root.keys.joinToString(",").take(80).ifBlank { "none" }
    }.getOrDefault("unparsable")

    /**
     * The stat names and values the card carries, so a playtime that is not called "playtime"
     * can be seen rather than guessed at.
     */
    private fun describeStats(body: String): String = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val cards = root.entries.firstOrNull { it.key.equals("Statscards", ignoreCase = true) }?.value
        val pairs = mutableListOf<String>()
        fun walk(element: kotlinx.serialization.json.JsonElement) {
            when (element) {
                is JsonObject -> {
                    val name = element["name"]?.jsonPrimitive?.contentOrNull
                        ?: element["label"]?.jsonPrimitive?.contentOrNull
                    val value = element["value"]?.jsonPrimitive?.contentOrNull
                    if (name != null && value != null && pairs.size < 8) pairs += name + "=" + value
                    element.values.forEach { walk(it) }
                }
                is JsonArray -> element.forEach { walk(it) }
                else -> Unit
            }
        }
        cards?.let { walk(it) }
        val named = pairs.joinToString(",").take(140).ifBlank { "no named stats" }
        // The raw start of the list, so a shape that is neither named pairs nor a map is visible
        // rather than another round of guessing.
        val raw = cards?.toString().orEmpty().replace("\n", " ").take(160)
        named + " raw " + raw
    }.getOrDefault("unreadable")

    /** Recorded once per sync: what the statscard answered, for the status line. */
    private var playtimeNote: String? = null

    private suspend fun fetchGamesPlayed(session: UbisoftSession): Map<String, String> {
        // The profile id is what profile endpoints want; "me" is tried second because it works on
        // some of them and costs one call.
        val ids = listOfNotNull(session.profileId.takeIf { it.isNotBlank() }, "me").distinct()
        for (id in ids) {
            val response = client.get("https://public-ubiservices.ubi.com/v1/profiles/$id/gamesplayed") {
                sessionHeaders(session, "en-US")
            }
            if (!response.status.isSuccess()) continue
            val played = parseGamesPlayed(response.bodyAsText())
            if (played.isNotEmpty()) return played
        }
        return emptyMap()
    }

    private fun io.ktor.client.request.HttpRequestBuilder.sessionHeaders(
        session: UbisoftSession,
        locale: String,
    ) {
        header("Authorization", "Ubi_v1 t=" + session.ticket)
        header("Ubi-AppId", APP_ID)
        header("Ubi-RequestedPlatformType", "uplay")
        header("Ubi-LocaleCode", locale)
        header("User-Agent", USER_AGENT)
        if (session.sessionId.isNotBlank()) header("Ubi-SessionId", session.sessionId)
    }

    private fun parseObject(body: String): JsonObject? = runCatching {
        json.parseToJsonElement(body).jsonObject
    }.getOrNull()

    private fun sessionFrom(root: JsonObject, ticket: String): UbisoftSession {
        val profileId = root.string("profileId")
        return UbisoftSession(
            userId = root.string("userId"),
            profileId = profileId,
            nameOnPlatform = root.string("nameOnPlatform").ifBlank { "Ubisoft player" },
            ticket = ticket,
            sessionId = root.string("sessionId"),
            rememberMeTicket = root.string("rememberMeTicket").ifBlank { null },
            avatarUrl = if (profileId.isBlank()) null else avatarUrlFor(profileId),
            lastSyncedLabel = "Never",
        )
    }

    private fun signInError(status: Int, body: String): String = when (status) {
        401 -> "Ubisoft rejected that email or password."
        403 -> "Ubisoft blocked this sign-in from the app. Try again in a few minutes."
        429 -> "Ubisoft is rate limiting sign-ins. Try again in a few minutes."
        else -> {
            val message = parseObject(body)?.string("message").orEmpty()
            if (message.isBlank()) "Ubisoft answered HTTP $status." else "Ubisoft answered HTTP $status: $message"
        }
    }

    companion object {
        /**
         * The Ubisoft Connect client application id. Ubisoft's gateway only serves password
         * sign-in on this one for outside clients: the website ids answer 403 and the console ids
         * answer "operation not allowed". Confirmed against the live service.
         */
        const val APP_ID = "f68a4bb5-608a-4ff2-8123-be8ef797e0a6"
        private const val SESSIONS_URL = "https://public-ubiservices.ubi.com/v3/profiles/sessions"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/72.0.3626.121 Safari/537.36"

        fun avatarUrlFor(profileId: String): String =
            "https://ubisoft-avatars.akamaized.net/$profileId/default_146_146.png"

        fun parseEntitlements(body: String): List<UbiEntitlement> {
            val root = runCatching {
                Json { ignoreUnknownKeys = true; isLenient = true }.parseToJsonElement(body)
            }.getOrNull() ?: return emptyList()
            val array = when (root) {
                is JsonArray -> root
                is JsonObject -> root["entitlements"]?.jsonArray
                    ?: root["data"]?.jsonArray
                    ?: return emptyList()
                else -> return emptyList()
            }
            return array.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                UbiEntitlement(
                    spaceId = obj.string("spaceId").ifBlank { obj.string("space_id") },
                    name = obj.string("name"),
                    gameId = obj.string("gameId"),
                )
            }.filter { it.spaceId.isNotBlank() }
        }

        fun parseOwnedGames(body: String): List<UbiGame> {
            val root = runCatching {
                Json { ignoreUnknownKeys = true; isLenient = true }.parseToJsonElement(body).jsonObject
            }.getOrNull() ?: return emptyList()
            val games = root["data"]?.jsonObject?.get("games")?.jsonArray ?: return emptyList()
            return games.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                UbiGame(spaceId = obj.string("spaceId"), name = obj.string("name"))
            }.filter { it.spaceId.isNotBlank() }
        }

        /** spaceId to a "Last played" label from the games-played list. */
        fun parseGamesPlayed(body: String): Map<String, String> {
            val root = runCatching {
                Json { ignoreUnknownKeys = true; isLenient = true }.parseToJsonElement(body)
            }.getOrNull() ?: return emptyMap()
            val array = when (root) {
                is JsonArray -> root
                is JsonObject -> root["gamesPlayed"]?.jsonArray ?: root["data"]?.jsonArray ?: return emptyMap()
                else -> return emptyMap()
            }
            val out = mutableMapOf<String, String>()
            for (element in array) {
                val obj = element as? JsonObject ?: continue
                val spaceId = obj.string("spaceId")
                val lastPlayed = obj["lastPlayed"]?.jsonObject?.string("date").orEmpty()
                if (spaceId.isNotBlank() && lastPlayed.isNotBlank()) {
                    out[spaceId] = "Last played " + lastPlayed.take(10)
                }
            }
            return out
        }

        /**
         * The statscard carries playtime as a formatted duration ("2h 31m") among other stats, so
         * pull the hours and minutes out of it rather than trusting a fixed field name.
         */
        /**
         * Playtime out of a statscard, whose payload is a `Statscards` list of named stats: the
         * stat whose name says time is the one taken and its value is read as seconds, the unit
         * Ubisoft's own play-time figure uses. The raw stat is kept for the status line, so a
         * wrong unit shows up as a number that does not match rather than passing silently.
         */
        fun parseStatscardMinutes(body: String): Int? {
            val root = runCatching {
                Json { ignoreUnknownKeys = true; isLenient = true }.parseToJsonElement(body)
            }.getOrNull() ?: return null
            var found: Long? = null
            var seen = ""
            fun walk(element: kotlinx.serialization.json.JsonElement, name: String) {
                when (element) {
                    is JsonObject -> {
                        val ownName = element["name"]?.jsonPrimitive?.contentOrNull
                            ?: element["label"]?.jsonPrimitive?.contentOrNull
                            ?: element["key"]?.jsonPrimitive?.contentOrNull
                            ?: name
                        for ((key, value) in element) {
                            if (key.equals("value", true) || key.equals("statValue", true) ||
                                key.equals("amount", true)
                            ) {
                                val number = value.jsonPrimitive.contentOrNull?.toLongOrNull()
                                if (number != null && ownName.contains("time", ignoreCase = true)) {
                                    if (found == null) {
                                        found = number
                                        seen = ownName + "=" + number + "s"
                                    }
                                }
                            }
                            walk(value, key)
                        }
                    }
                    is JsonArray -> element.forEach { walk(it, name) }
                    else -> Unit
                }
            }
            walk(root, "")
            val seconds = found ?: return null
            statscardNote = seen
            return (seconds / 60L).toInt()
        }

        /** The stat the playtime came from, for the status line. */
        private var statscardNote: String? = null

        fun parsePlaytimeMinutes(body: String): Int? {
            val match = Regex("(?i)(\\d+)\\s*h\\s*(\\d+)?\\s*m?").find(body) ?: return null
            val hours = match.groupValues.getOrNull(1)?.toIntOrNull() ?: return null
            val minutes = match.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
            return hours * 60 + minutes
        }
    }
}

data class UbiEntitlement(
    val spaceId: String = "",
    val name: String = "",
    val gameId: String = "",
)

data class UbiGame(
    val spaceId: String = "",
    val name: String = "",
)

private fun JsonObject.string(key: String): String =
    runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()
