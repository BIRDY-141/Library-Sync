package com.example.librarysync

import com.example.librarysync.data.SteamArtLookup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Box art from Steam's store search, with a guard: a wrong match would put another game's art on
 * his card, which is worse than no art at all.
 */
class SteamArtLookupTest {

    @Test
    fun titlesNormalisePastTrademarkMarksAndPunctuation() {
        assertEquals("titanfall 2", SteamArtLookup.normaliseTitle("Titanfall® 2"))
        assertEquals("star wars jedi fallen order", SteamArtLookup.normaliseTitle("STAR WARS Jedi: Fallen Order™"))
        assertEquals("need for speed heat", SteamArtLookup.normaliseTitle("Need for Speed™ Heat"))
    }

    @Test
    fun editionWordsDoNotChangeWhichGameItIs() {
        assertEquals("mass effect", SteamArtLookup.coreTitle("Mass Effect™ Legendary Edition"))
        assertTrue(SteamArtLookup.isCloseMatch("Mass Effect Legendary Edition", "Mass Effect™ Legendary Edition"))
        assertTrue(SteamArtLookup.isCloseMatch("Battlefield 2042", "Battlefield™ 2042"))
        assertTrue(SteamArtLookup.isCloseMatch("A Way Out", "A Way Out"))
    }

    @Test
    fun aDifferentGameIsRefused() {
        // Same franchise, different game: must not take it.
        assertTrue(!SteamArtLookup.isCloseMatch("Titanfall 2", "Titanfall"))
        assertTrue(!SteamArtLookup.isCloseMatch("Battlefield 2042", "Battlefield V"))
        assertTrue(!SteamArtLookup.isCloseMatch("The Sims 4", "The Sims 3"))
    }

    @Test
    fun theSearchResultBecomesACapsuleUrlOnlyWhenTheNameMatches() {
        val body = """
            {"items":[{"id":1237970,"name":"Titanfall® 2","tiny_image":"https://x/t.jpg"},
                      {"id":999,"name":"Some Other Game","tiny_image":"https://x/o.jpg"}]}
        """.trimIndent()
        assertEquals(
            "https://cdn.cloudflare.steamstatic.com/steam/apps/1237970/header.jpg",
            SteamArtLookup.parseSearch(body, "Titanfall 2"),
        )
        assertNull(SteamArtLookup.parseSearch(body, "Titanfall 3"))
        assertNull(SteamArtLookup.parseSearch("{}", "Titanfall 2"))
    }
}
