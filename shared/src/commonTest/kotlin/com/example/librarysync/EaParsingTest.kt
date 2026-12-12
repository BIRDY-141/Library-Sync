package com.example.librarysync

import com.example.librarysync.data.EaRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * EA's library now comes from one GraphQL endpoint, and its payload shape is the only thing
 * between his account and an empty screen. These pin the readers so a shape change fails a test
 * instead of quietly emptying the library.
 */
class EaParsingTest {

    @Test
    fun thePlayerIsReadFromTheIdentityQuery() {
        val body = """{"data":{"me":{"player":{"pd":1006728660154,"psd":"abc","displayName":"BIRDY_S141"}}}}"""
        val player = EaRepository.parsePlayer(body)
        assertEquals("1006728660154", player?.first)
        assertEquals("abc", player?.second)
        assertEquals("BIRDY_S141", player?.third)
    }

    @Test
    fun anErrorPayloadHasNoPlayer() {
        val body = """{"errors":[{"message":"Not authenticated."}],"data":null}"""
        assertNull(EaRepository.parsePlayer(body))
        assertNull(EaRepository.parsePlayer("not json"))
    }

    @Test
    fun ownedGamesComeFromTheItemsArray() {
        val body = """
            {"data":{"me":{"ownedGameProducts":{"items":[
              {"id":"Origin.OFR.50.0001","status":"ACTIVE",
               "product":{"id":"1001","name":"Battlefield 2042","gameSlug":"battlefield",
                 "baseItem":{"title":"Battlefield 2042","gameType":"BASE_GAME"}}},
              {"id":"","status":"ACTIVE","product":{"id":"","name":"","baseItem":null}}
            ]}}}}
        """.trimIndent()
        val games = EaRepository.parseOwnedGames(body)
        assertEquals(1, games.size)
        assertEquals("Battlefield 2042", games[0].title)
        assertEquals("ea-Origin.OFR.50.0001", games[0].toGame(emptySet())?.id)
    }

    @Test
    fun aTitleFallsBackToTheProductNameThenToTheId() {
        val body = """
            {"data":{"me":{"ownedGameProducts":{"items":[
              {"id":"x1","product":{"name":"No base item"}},
              {"id":"x2","product":null}
            ]}}}}
        """.trimIndent()
        val games = EaRepository.parseOwnedGames(body)
        assertEquals("No base item", games[0].title)
        assertEquals("EA game x2", games[1].title)
    }

    @Test
    fun theQueryIsEncodedForTheUrl() {
        val encoded = EaRepository.encode("query{me{player{pd psd}}}")
        assertTrue(encoded.startsWith("query%7Bme%7Bplayer%7Bpd%20psd%7D%7D%7D"))
        assertTrue(!encoded.contains(" "))
        assertTrue(!encoded.contains("{"))
    }

    @Test
    fun theDiagnosticsLineCountsAndNamesOnly() {
        val line = EaRepository.describeLibrary(
            200,
            listOf(com.example.librarysync.data.EaOwnedGame("1", "Battlefield", "bf", "ACTIVE")),
            "{}",
        )
        assertTrue(line.contains("HTTP 200"))
        assertTrue(line.contains("items 1"))
        assertTrue(line.contains("Battlefield"))
    }
}
