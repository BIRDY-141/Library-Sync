package com.example.librarysync

import com.example.librarysync.data.SteamRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The achievements page embeds its React Query cache as an escaped JS string. These tests use
 * payloads in the shape Steam actually serves: an empty one for an anonymous fetch, and a
 * populated one for a signed-in fetch.
 */
class CommunityAchievementParseTest {

    private fun page(innerJson: String): String = """
        <html><script>window.__DATA__ = "{\"state\":{\"data\":$innerJson,\"status\":\"success\"},\"queryKey\":[\"achievements\",620,\"user_achievements\",\"76561197960435530\"]}"</script></html>
    """.trimIndent()

    @Test
    fun anonymousPayloadWithNoStateReturnsNull() {
        val html = page("""{"appid":620,"steamid":"76561197960435530","achievements":{},"groups":{},"schema_hash":0}""")
        assertNull(SteamRepository.parseCommunityUserAchievements(html, 620))
    }

    @Test
    fun objectShapeMapsApiNamesToUnlockedState() {
        val html = page(
            """{"appid":620,"steamid":"76561197960435530","achievements":{"ACH.SURVIVE_CONTAINER_RIDE":{"earned":true,"earned_time":1700000000},"ACH.WAKE_UP":{"earned":false}},"groups":{},"schema_hash":0}""",
        )
        val parsed = SteamRepository.parseCommunityUserAchievements(html, 620)
        assertEquals(true, parsed?.get("ACH.SURVIVE_CONTAINER_RIDE"))
        assertEquals(false, parsed?.get("ACH.WAKE_UP"))
    }

    @Test
    fun arrayShapeAndNumericTimestampsAlsoWork() {
        val html = page(
            """{"appid":620,"achievements":[{"apiname":"ACH.LASER","earned_time":0},{"apiname":"ACH.TRIPLE_LASER","earned_time":1712000000}],"groups":{}}""",
        )
        val parsed = SteamRepository.parseCommunityUserAchievements(html, 620)
        assertEquals(false, parsed?.get("ACH.LASER"))
        assertEquals(true, parsed?.get("ACH.TRIPLE_LASER"))
    }

    @Test
    fun pageWithoutTheQueryKeyIsIgnored() {
        assertNull(SteamRepository.parseCommunityUserAchievements("<html>nothing here</html>", 620))
        assertNull(SteamRepository.parseCommunityUserAchievements("", 620))
    }

    @Test
    fun normalizedKeysAreAlsoPresentSoSchemaNamesCanMatch() {
        val html = page(
            """{"appid":620,"achievements":{"ACH.SURVIVE_CONTAINER_RIDE":{"earned":true}},"groups":{}}""",
        )
        val parsed = SteamRepository.parseCommunityUserAchievements(html, 620)
        assertTrue(parsed != null)
        assertEquals(true, parsed["achsurvivecontainerride"])
    }
}
