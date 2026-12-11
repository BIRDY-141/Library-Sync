package com.example.librarysync.data

import com.example.librarysync.domain.model.Game
import com.example.librarysync.domain.model.GamePlatform
import com.example.librarysync.domain.model.GogSession
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The GOG session we keep is the web session itself: cookies from the in-app sign-in. */
class GogSessionExpiredException : Exception(
    "Your GOG session has expired. Sign in to GOG again to refresh the library.",
)

@Serializable
data class GogUserDataDto(
    @SerialName("isLoggedIn") val isLoggedIn: Boolean = false,
    @SerialName("userId") val userId: String = "",
    @SerialName("username") val username: String = "",
)

@Serializable
data class GogFilteredProductsDto(
    val page: Int = 1,
    @SerialName("totalPages") val totalPages: Int = 1,
    @SerialName("totalProducts") val totalProducts: Int = 0,
    val products: List<GogProductDto> = emptyList(),
)

@Serializable
data class GogProductDto(
    val id: Long = 0,
    val title: String = "",
    val image: String = "",
    val url: String = "",
    val category: String? = null,
    @SerialName("isMovie") val isMovie: Boolean = false,
    val worksOn: GogWorksOnDto = GogWorksOnDto(),
)

@Serializable
data class GogWorksOnDto(
    @SerialName("Windows") val windows: Boolean = false,
    @SerialName("Mac") val mac: Boolean = false,
    @SerialName("Linux") val linux: Boolean = false,
)

data class GogAccount(
    val userId: String,
    val username: String,
)

/**
 * Reads the signed-in user's GOG library.
 *
 * GOG has no public API for a third-party app to read an account's library (see the branch notes),
 * so this uses the same web endpoints the GOG site itself uses, authorized by the session cookies
 * captured during the in-app sign-in. No client id, secret, or borrowed Galaxy credentials.
 *
 * What GOG gives us here: the owned products with title, cover, store url, category and platform
 * support. Playtime, last played and achievements are not in these responses.
 */
class GogRepository(
    private val client: HttpClient = createPlatformHttpClient(),
) {
    private val gogJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    suspend fun fetchAccount(cookies: String): Result<GogAccount> = runCatching {
        val response = get("https://embed.gog.com/userData.json", cookies)
        val body = requireJson(response)
        val parsed = runCatching { gogJson.decodeFromString<GogUserDataDto>(body) }.getOrNull()
            ?: throw GogSessionExpiredException()
        if (!parsed.isLoggedIn || parsed.userId.isBlank()) throw GogSessionExpiredException()
        GogAccount(userId = parsed.userId, username = parsed.username.ifBlank { "GOG user" })
    }

    suspend fun syncGogLibrary(
        session: GogSession,
        existingFavorites: Set<String>,
    ): Result<List<Game>> = runCatching {
        val cookies = session.cookies?.takeIf { it.isNotBlank() } ?: throw GogSessionExpiredException()

        val first = fetchProductPage(cookies, page = 1)
        val products = buildList {
            addAll(first.products)
            // GOG serves 100 per page; ask for the rest only when there is more to ask for.
            for (page in 2..first.totalPages.coerceAtMost(MAX_PAGES)) {
                addAll(fetchProductPage(cookies, page).products)
            }
        }

        products
            .filterNot { it.isMovie || it.id <= 0L }
            .distinctBy { it.id }
            .map { it.toGame(existingFavorites) }
    }

    private suspend fun fetchProductPage(cookies: String, page: Int): GogFilteredProductsDto {
        val response = get(
            "https://embed.gog.com/account/getFilteredProducts?mediaType=1&page=$page&sortBy=title",
            cookies,
        )
        val body = requireJson(response)
        return runCatching { gogJson.decodeFromString<GogFilteredProductsDto>(body) }.getOrNull()
            ?: throw GogSessionExpiredException()
    }

    private suspend fun get(url: String, cookies: String): HttpResponse =
        client.get(url) {
            header("Cookie", cookies)
            header("Accept", "application/json")
            header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/125.0 Mobile Safari/537.36",
            )
        }

    /**
     * Without a session both endpoints answer with a redirect to the login page, which the client
     * follows into HTML. That is an expired session, not a broken response.
     */
    private suspend fun requireJson(response: HttpResponse): String {
        if (response.status.value !in 200..299) {
            if (response.status.value in 300..399) throw GogSessionExpiredException()
            throw Exception("GOG answered HTTP ${response.status.value}.")
        }
        val body = response.bodyAsText()
        if (body.trimStart().startsWith("<")) throw GogSessionExpiredException()
        return body
    }

    companion object {
        private const val MAX_PAGES = 40

        /** Turns one GOG product into the app's own Game row. */
        fun GogProductDto.toGame(existingFavorites: Set<String>): Game {
            val gameId = "gog-$id"
            return Game(
                id = gameId,
                title = title.ifBlank { "GOG game $id" },
                platforms = listOf(GamePlatform.GOG),
                // GOG does not expose playtime or last played through these endpoints.
                playtimeMinutes = 0,
                playtimeKnown = false,
                recentPlaytimeMinutes = 0,
                lastPlayedLabel = "Not tracked by GOG",
                lastPlayedEpochOrder = 0L,
                genres = listOfNotNull(category?.takeIf { it.isNotBlank() }),
                coverUrl = coverUrlFor(image),
                isFavorite = gameId in existingFavorites,
            )
        }

        fun coverUrlFor(image: String): String? {
            val trimmed = image.trim()
            if (trimmed.isEmpty()) return null
            return when {
                trimmed.startsWith("//") -> "https:$trimmed"
                trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
                trimmed.startsWith("/") -> "https://images.gog.com$trimmed"
                else -> "https://images.gog.com/$trimmed"
            }
        }

        fun buildOwnedIdsUrl(): String = "https://embed.gog.com/user/data/games"

        fun buildProductsUrl(page: Int): String =
            "https://embed.gog.com/account/getFilteredProducts?mediaType=1&page=$page&sortBy=title"
    }
}
