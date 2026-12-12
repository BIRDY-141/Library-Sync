package com.example.librarysync.data

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Box art from Steam's public store search, by title.
 *
 * EA's own API would not name an art field (its gateway answers every bad field with the same
 * generic validation error), and per-page og:image only covers some titles. Steam's store search
 * needs no key, answers in one call per title, and carries the appid whose capsule art is public.
 * The guard matters: a wrong match would put someone else's box art on a game, so a hit is only
 * accepted when the returned name is close to the title we asked for.
 */
class SteamArtLookup(
    private val client: HttpClient = createPlatformHttpClient(),
) {
    private val cache = mutableMapOf<String, String?>()

    suspend fun artFor(title: String): String? {
        val key = normaliseTitle(title)
        if (key.isBlank()) return null
        if (cache.containsKey(key)) return cache[key]
        val found = runCatching { search(title) }.getOrNull()
        cache[key] = found
        return found
    }

    private suspend fun search(title: String): String? {
        val response = client.get("https://store.steampowered.com/api/storesearch/") {
            parameter("term", title)
            parameter("cc", "us")
            parameter("l", "en")
            header("User-Agent", USER_AGENT)
            header("Accept", "application/json")
        }
        if (response.status.value !in 200..299) return null
        return parseSearch(response.bodyAsText(), title)
    }

    /** Whether the image URL actually serves an image, so a blank tile can be diagnosed. */
    suspend fun imageStatus(url: String): String = runCatching {
        val response = client.get(url) {
            header("User-Agent", USER_AGENT)
        }
        response.status.value.toString() + " " +
            (response.headers["Content-Type"] ?: "no content-type")
    }.getOrElse { error -> "no answer: " + (error.message ?: "unknown") }

    /** One short line about what the store search actually answered, for the diagnostics tap. */
    suspend fun diagnose(title: String): String = runCatching {
        val response = client.get("https://store.steampowered.com/api/storesearch/") {
            parameter("term", title)
            parameter("cc", "us")
            parameter("l", "en")
            header("User-Agent", USER_AGENT)
            header("Accept", "application/json")
        }
        val body = response.bodyAsText()
        "search " + response.status.value + " len=" + body.length +
            " art=" + (parseSearch(body, title) ?: "none")
    }.getOrElse { error -> "search failed: " + (error.message ?: "unknown") }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Mobile Safari/537.36"

        fun headerImageUrl(appId: String): String =
            "https://cdn.cloudflare.steamstatic.com/steam/apps/" + appId + "/header.jpg"

        /** Lowercase, no trademark marks, no punctuation, single spaces. */
        fun normaliseTitle(title: String): String {
            val stripped = buildString {
                for (ch in title) {
                    when {
                        ch.isLetterOrDigit() -> append(ch.lowercaseChar())
                        ch == ' ' || ch == '-' || ch == ':' || ch == '\'' || ch == ',' -> append(' ')
                    }
                }
            }
            return stripped.split(' ').filter { it.isNotBlank() }.joinToString(" ")
        }

        /** Edition words that do not change which game this is. */
        private val EDITION_WORDS = setOf(
            "edition", "definitive", "deluxe", "ultimate", "standard", "gold", "legendary",
            "complete", "premium", "remastered", "digital",
        )

        fun coreTitle(title: String): String =
            normaliseTitle(title).split(' ').filter { it !in EDITION_WORDS }.joinToString(" ")

        /**
         * True when the Steam hit is the same game. Equal after normalising, or one contains the
         * other and they are not wildly different lengths.
         */
        fun isCloseMatch(asked: String, candidate: String): Boolean {
            val a = normaliseTitle(asked)
            val b = normaliseTitle(candidate)
            if (a.isEmpty() || b.isEmpty()) return false
            if (a == b) return true
            // A different number in the title is a different game: Titanfall 2 is not Titanfall,
            // The Sims 4 is not The Sims 3.
            if (numbersIn(a) != numbersIn(b)) return false
            val ca = coreTitle(asked)
            val cb = coreTitle(candidate)
            if (ca.isNotEmpty() && ca == cb) return true
            val shorter = if (a.length <= b.length) a else b
            val longer = if (a.length <= b.length) b else a
            if (shorter.length < 4) return false
            return longer.contains(shorter) && shorter.length.toDouble() / longer.length >= 0.6
        }

        /** Numeric tokens in a normalised title, so sequels do not get each other's art. */
        fun numbersIn(normalised: String): List<String> =
            normalised.split(' ').filter { token -> token.isNotEmpty() && token.all { it.isDigit() } }

        /** items[] -> the first hit whose name passes the guard, as a header image URL. */
        fun parseSearch(body: String, askedTitle: String): String? {
            val root = runCatching {
                Json { ignoreUnknownKeys = true; isLenient = true }.parseToJsonElement(body).jsonObject
            }.getOrNull() ?: return null
            val items = root["items"] as? JsonArray ?: return null
            for (element in items) {
                val item = element as? JsonObject ?: continue
                val name = item["name"]?.jsonPrimitive?.contentOrNull ?: continue
                if (!isCloseMatch(askedTitle, name)) continue
                val appId = item["id"]?.jsonPrimitive?.contentOrNull ?: continue
                if (appId.isBlank()) continue
                return headerImageUrl(appId)
            }
            return null
        }
    }
}
