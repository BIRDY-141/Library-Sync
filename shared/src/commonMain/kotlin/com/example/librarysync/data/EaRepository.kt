package com.example.librarysync.data

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText

/**
 * Asks EA's own gateway whether the token the browser view captured is worth anything.
 *
 * This is a probe, not a library reader. One call answers the only question the experiment asks:
 * does EA accept this token. Nothing here builds a library, a playtime total or an achievement
 * count on top of a guess.
 */
class EaRepository(
    private val client: HttpClient = createPlatformHttpClient(),
) {
    data class Probe(val status: Int, val verdict: String)

    suspend fun probeToken(token: String): Probe {
        if (token.isBlank()) return Probe(0, "no token to check")
        val response = runCatching {
            client.get("https://gateway.ea.com/proxy/identity/pids/me") {
                header("Authorization", "Bearer " + token)
                header("AuthToken", token)
                header("X-AuthToken", token)
                header("Accept", "application/json")
                header("User-Agent", USER_AGENT)
            }
        }.getOrElse { error ->
            return Probe(0, "EA's gateway did not answer: " + (error.message ?: "unknown error"))
        }
        val body = response.bodyAsText()
        val status = response.status.value
        val verdict = when {
            status == 401 || status == 403 -> "EA refused the token (HTTP $status)"
            status !in 200..299 -> "EA's gateway answered HTTP $status"
            else -> "EA accepted the token"
        }
        return Probe(status, verdict + " " + body.take(120).replace("\n", " ").trim())
    }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
