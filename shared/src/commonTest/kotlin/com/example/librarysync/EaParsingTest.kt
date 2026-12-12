package com.example.librarysync

import com.example.librarysync.data.EaRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * EA's library comes back as JSON and XML from endpoints that change shape quietly. These pin the
 * readers so a shape change shows up as a failing test instead of an empty library on his phone.
 */
class EaParsingTest {

    @Test
    fun entitlementsAreReadFromTheConsolidatedPayload() {
        val body = """
            {"entitlements":[
              {"offerId":"Origin.OFR.50.0001","productId":"1001","masterTitleId":"777",
               "multiplayerId":"mp-1","displayName":"Battlefield","entitlementType":"ORIGIN",
               "pidId":"1006728660154"},
              {"offerId":"","productId":"","masterTitleId":"","displayName":"junk"}
            ]}
        """.trimIndent()
        val parsed = EaRepository.parseEntitlements(body)
        assertEquals(1, parsed.size)
        assertEquals("Origin.OFR.50.0001", parsed[0].offerId)
        assertEquals("777", parsed[0].masterTitleId)
        assertEquals("mp-1", parsed[0].multiplayerId)
    }

    @Test
    fun aPayloadThatIsNotJsonYieldsNoEntitlements() {
        assertTrue(EaRepository.parseEntitlements("<html>nope</html>").isEmpty())
        assertTrue(EaRepository.parseEntitlements("{}").isEmpty())
    }

    @Test
    fun achievementsAreKeyedByTitleAndCarryTheUnlockedFlag() {
        val body = """
            {"777":{"achievements":{
               "a1":{"complete":"true","name":"First blood"},
               "a2":{"complete":"false","name":"Second"}}}}
        """.trimIndent()
        val parsed = EaRepository.parseAchievements(body)
        assertEquals(2, parsed["777"]?.size)
        assertTrue(parsed["777"]!!.first().unlocked)
        assertEquals(1, parsed["777"]!!.count { it.unlocked })
    }

    @Test
    fun xmlTagsAreReadForIdentityAndPlaytime() {
        assertEquals("1006728660154", EaRepository.xmlTag("<pid><pidId>1006728660154</pidId></pid>", "pidId"))
        assertEquals("7200", EaRepository.xmlTag("<usage><total>7200</total></usage>", "total"))
        assertEquals(null, EaRepository.xmlTag("<usage/>", "total"))
    }
}
