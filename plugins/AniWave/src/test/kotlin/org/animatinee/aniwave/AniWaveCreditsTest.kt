// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.ActorRole
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AniWaveCreditsTest {
    private val url = "https://aniwave.cx/watch/77/ep-1"
    private val title = """{"status":"success","data":{"id":77,"format":"TV","title":{"english":"Example"},
        "synopsis":"Publisher synopsis.","rating":8.16,"ageRating":"PG-13","episodes":[{"episodeNumber":1}]}}"""
    private val credits = """{"data":{"Media":{"id":77,"averageScore":79,"characters":{"edges":[
        {"role":"MAIN","node":{"name":{"full":"Lead"},"image":{"medium":"https://img.test/lead.jpg"}},
         "japanese":[{"name":{"full":"Original Voice"}}],
         "english":[{"name":{"full":"Dub Voice"},"image":{"medium":"http://unsafe.test/pic"}}]},
        {"role":"SUPPORTING","node":{"name":{"full":"Other"}},"english":[{"name":{"full":"Other Voice"}}]},
        {"role":"MAIN","node":{"name":{"full":"Second"}},"japanese":[{"name":{"full":"Second Voice"}}]}
    ]}}}}"""

    @Test fun castUsesTheSelectedEditionAndSharesOneMetadataRequest() = runBlocking {
        var requests = 0
        val provider = AniWaveProvider({ title }, { _, body ->
            requests++
            assertTrue(body.contains("voiceActors"))
            credits
        })
        val dub = provider.load("$url#dub")
        assertEquals(8.16, requireNotNull(dub.score).toDouble(10), 0.01)
        assertEquals("PG-13", dub.contentRating)
        val actor = requireNotNull(dub.actors).single()
        assertEquals(ActorRole.Main, actor.role)
        assertEquals("Lead", actor.actor.name)
        assertEquals("https://img.test/lead.jpg", actor.actor.image)
        assertEquals("Dub Voice", actor.voiceActor?.name)
        assertNull(actor.voiceActor?.image)
        val sub = provider.load("$url#sub")
        assertEquals(listOf("Original Voice", "Second Voice"), sub.actors?.map { it.voiceActor?.name })
        assertEquals("Publisher synopsis.", sub.plot)
        assertEquals(1, requests)
    }

    @Test fun invalidPublisherScoreUsesOnlyTheSameTitlesAniListScore() = runBlocking {
        val movie = title.replace("8.16", "999").replace("TV", "MOVIE")
        val response = AniWaveProvider({ movie }, { _, _ -> credits }).load(url)
        assertEquals(79, requireNotNull(response.score).toInt(100))
        assertEquals("Original Voice", response.actors?.first()?.voiceActor?.name)
        val wrong = AniWaveProvider({ movie }, { _, _ -> credits.replace("77", "78") }).load(url)
        assertNull(wrong.actors)
        assertNull(wrong.score)
        assertEquals("Publisher synopsis.", wrong.plot)
    }

    @Test fun classificationRequiresMatchingCanonicalIdAndNeverUsesTheAudienceScore() = runBlocking {
        val page = """<link rel="canonical" href="https://myanimelist.net/anime/88/Example">
            <div><span class="dark_text">Rating:</span> R - 17+ (violence)</div>
            <span itemprop="ratingValue">7.62</span>"""
        val detail = title.replace("\"rating\":8.16,\"ageRating\":\"PG-13\"", "\"malId\":88")
        fun provider(html: String) = AniWaveProvider({ endpoint ->
            if (endpoint == "https://myanimelist.net/anime/88") html else detail
        }, { _, _ -> throw java.io.IOException("Unavailable") })
        val result = provider(page).load(url)
        assertEquals("R", result.contentRating)
        assertEquals(7.62, requireNotNull(result.score).toDouble(10), 0.01)
        val wrong = provider(page.replace("/88/", "/888/")).load(url)
        assertNull(wrong.contentRating)
        assertNull(wrong.score)
        assertEquals("Publisher synopsis.", wrong.plot)
    }
}
