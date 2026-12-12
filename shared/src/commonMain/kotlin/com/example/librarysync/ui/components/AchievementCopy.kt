package com.example.librarysync.ui.components

import com.example.librarysync.domain.model.Game
import com.example.librarysync.domain.model.GamePlatform

/**
 * What a card says when there are no achievements to show.
 *
 * It used to say "No Steam achievements" on every card, so an EA game claimed to have no Steam
 * achievements, which is true and useless. The line now names the service the game came from.
 */
/** The service's own name, so copy never calls an EA game a Steam game. */
fun serviceLabelFor(game: Game): String = when (game.platforms.firstOrNull()) {
    GamePlatform.STEAM -> "Steam"
    GamePlatform.GOG -> "GOG"
    GamePlatform.UBISOFT -> "Ubisoft"
    GamePlatform.EA -> "EA"
    GamePlatform.EPIC -> "Epic"
    null -> "this service"
}

fun noAchievementsLabel(game: Game): String =
    if (game.platforms.isEmpty()) {
        "No achievements reported yet"
    } else {
        "No " + serviceLabelFor(game) + " achievements"
    }

/**
 * The card shows a service name, an account and a count. A raw HTTP line is debugging detail, not
 * something to read on a phone: it lives behind a tap. Only a short human line appears by itself,
 * and only when the last sync actually failed.
 */
fun cardFailureLine(diagnostics: String?): String? {
    if (diagnostics.isNullOrBlank()) return null
    // Art and avatar notes ride on the same line but are not the sync. A cover that would not
    // resolve must never tell him the sync failed.
    val syncPart = diagnostics.split(';')
        .map { it.trim() }
        .filterNot { it.startsWith("art", ignoreCase = true) }
        .filterNot { it.startsWith("avatar", ignoreCase = true) }
        .joinToString("; ")
    if (syncPart.isBlank()) return null
    val looksFailed = syncPart.contains("failed", ignoreCase = true) ||
        syncPart.contains("HTTP 4", ignoreCase = true) ||
        syncPart.contains("HTTP 5", ignoreCase = true) ||
        syncPart.contains("did not answer", ignoreCase = true) ||
        syncPart.contains("expired", ignoreCase = true)
    return if (looksFailed) "Last sync did not finish. Tap the status to see why." else null
}

/**
 * GOG's API exposes neither playtime nor achievements to a third-party client: playtime lives in
 * Galaxy's own database on the desktop, and the achievements endpoint answers "OAuth2
 * authentication required" without Galaxy's client secret. An empty slot on the card would claim
 * something is missing, so the GOG card does not show the two slots at all.
 */
private val NO_PLAYTIME_OR_ACHIEVEMENTS = setOf(GamePlatform.GOG, GamePlatform.UBISOFT)

fun showsPlaytime(game: Game): Boolean =
    game.platforms.firstOrNull() !in NO_PLAYTIME_OR_ACHIEVEMENTS

fun showsAchievements(game: Game): Boolean =
    game.platforms.firstOrNull() !in NO_PLAYTIME_OR_ACHIEVEMENTS
