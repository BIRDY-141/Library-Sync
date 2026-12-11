package com.example.librarysync.data

import com.example.librarysync.domain.model.Game
import com.example.librarysync.domain.model.GamePlatform
import com.example.librarysync.domain.model.GogSession
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json

class GogRepository {
    @Suppress("UNUSED_PARAMETER")
    suspend fun syncGogLibrary(
        session: GogSession,
        existingFavorites: Set<String>,
    ): Result<List<Game>> = runCatching {
        // Placeholder for real GOG API call.
        // E.g. https://embed.gog.com/userData.json or https://gog.com/account/getFilteredProducts

        // Simulating network delay
        delay(1500)

        // Mock GOG games for demonstration of integration
        val mockGames = listOf(
            Game(
                id = "gog-1207658924",
                title = "Cyberpunk 2077",
                platforms = listOf(GamePlatform.GOG),
                playtimeMinutes = 4500,
                recentPlaytimeMinutes = 120,
                lastPlayedLabel = "Yesterday",
                lastPlayedEpochOrder = 1716300000L,
                coverUrl = "https://images.gog-statics.com/4ddb6fb1a5254df3a354bbbc7fa1286c47672bfbb0ee6cc7db2bbfd21fc92329_product_card_v2_mobile_slider_639.jpg",
                iconUrl = "https://images.gog-statics.com/00e82c5f949ce280bf485e94b2326b52784efd5d4d39f7a7da0eb3fbb45ad8b9.jpg",
                isFavorite = "gog-1207658924" in existingFavorites,
                totalAchievementsOverride = 44,
                unlockedAchievementsOverride = 15,
                achievementsLoaded = true,
            ),
            Game(
                id = "gog-1207664643",
                title = "The Witcher 3: Wild Hunt",
                platforms = listOf(GamePlatform.GOG),
                playtimeMinutes = 9000,
                recentPlaytimeMinutes = 0,
                lastPlayedLabel = "Last year",
                lastPlayedEpochOrder = 1616300000L,
                coverUrl = "https://images.gog-statics.com/5643a7c831df452d29005caeca24c28cebfaa6facaef711d599c6dd8c5c7ce92_product_card_v2_mobile_slider_639.jpg",
                isFavorite = "gog-1207664643" in existingFavorites,
                totalAchievementsOverride = 78,
                unlockedAchievementsOverride = 78,
                achievementsLoaded = true,
            )
        )

        mockGames
    }
}
