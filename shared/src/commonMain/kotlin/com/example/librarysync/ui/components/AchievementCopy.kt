package com.example.librarysync.ui.components

import com.example.librarysync.domain.model.Game
import com.example.librarysync.domain.model.GamePlatform

/**
 * What a card says when there are no achievements to show.
 *
 * It used to say "No Steam achievements" on every card, so an EA game claimed to have no Steam
 * achievements, which is true and useless. The line now names the service the game came from.
 */
fun noAchievementsLabel(game: Game): String = when (game.platforms.firstOrNull()) {
    GamePlatform.STEAM -> "No Steam achievements"
    GamePlatform.GOG -> "No GOG achievements"
    GamePlatform.UBISOFT -> "No Ubisoft achievements"
    GamePlatform.EA -> "No EA achievements"
    GamePlatform.EPIC -> "No Epic achievements"
    null -> "No achievements reported yet"
}
