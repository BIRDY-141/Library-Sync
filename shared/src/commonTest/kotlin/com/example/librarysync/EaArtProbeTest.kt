package com.example.librarysync

import com.example.librarysync.data.EaRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The art probe is a throwaway query: its failure must cost art and nothing else, and its answer
 * must be readable both when EA names a field and when EA refuses to.
 */
class EaArtProbeTest {

    @Test
    fun introspectionFieldsAreRead() {
        val body = """{"data":{"__type":{"fields":[{"name":"id"},{"name":"name"},{"name":"tileImage"}]}}}"""
        assertEquals(listOf("id", "name", "tileImage"), EaRepository.parseTypeFields(body))
        assertTrue(EaRepository.parseTypeFields("{}").isEmpty())
        assertTrue(EaRepository.parseTypeFields("not json").isEmpty())
    }

    @Test
    fun easRefusalIsKeptVerbatim() {
        val body = """{"errors":[{"message":"Cannot query field \"image\" on type \"GameProduct\"."}],"data":null}"""
        assertEquals(
            "EA said: Cannot query field \"image\" on type \"GameProduct\".",
            EaRepository.extractGraphqlError(body),
        )
        assertNull(EaRepository.extractGraphqlError("{}"))
    }

    @Test
    fun theArtQueryAsksForTheFieldItWasGiven() {
        val query = EaRepository.artQuery("tileImage")
        assertTrue(query.contains("product{id name gameSlug tileImage}"))
        assertTrue(query.contains("ownedGameProducts"))
    }

    @Test
    fun artIsReadPerSlugWhateverShapeItArrivesIn() {
        val body = """
            {"data":{"me":{"ownedGameProducts":{"items":[
              {"id":"1","product":{"id":"1","name":"A","gameSlug":"apex-legends","tileImage":"https://drop-assets.ea.com/a.jpg"}},
              {"id":"2","product":{"id":"2","name":"B","gameSlug":"a-way-out","tileImage":{"path":"//cdn.example/b.jpg"}}}
            ]}}}}
        """.trimIndent()
        val art = EaRepository.parseArt(body, "tileImage")
        assertEquals("https://drop-assets.ea.com/a.jpg", art["apex-legends"])
        assertEquals("https://cdn.example/b.jpg", art["a-way-out"])
    }

    @Test
    fun artValuesAreNormalisedOrDropped() {
        assertEquals("https://x/y.jpg", EaRepository.artValueToUrl(
            kotlinx.serialization.json.JsonPrimitive("https://x/y.jpg"),
        ))
        assertEquals("https://x/y.jpg", EaRepository.artValueToUrl(
            kotlinx.serialization.json.JsonPrimitive("//x/y.jpg"),
        ))
        assertNull(EaRepository.artValueToUrl(kotlinx.serialization.json.JsonPrimitive("not a url")))
        assertNull(EaRepository.artValueToUrl(null))
    }
}
