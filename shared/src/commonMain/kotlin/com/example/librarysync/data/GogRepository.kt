package com.example.librarysync.data

import com.example.librarysync.domain.model.Game
import com.example.librarysync.domain.model.GogSession

/**
 * GOG has no public, key-free endpoint that returns a user's owned games.
 * A real integration needs either the user's GOG session cookies against
 * https://embed.gog.com/account/getFilteredProducts or a registered GOG OAuth client.
 *
 * Until one of those exists this reports "not implemented" instead of returning
 * made-up games, so the library never shows titles the user does not own.
 */
class GogRepository {
    @Suppress("UNUSED_PARAMETER")
    suspend fun syncGogLibrary(
        session: GogSession,
        existingFavorites: Set<String>,
    ): Result<List<Game>> = Result.failure(
        UnsupportedOperationException(
            "GOG library sync is not implemented yet. Nothing was fetched.",
        ),
    )
}
