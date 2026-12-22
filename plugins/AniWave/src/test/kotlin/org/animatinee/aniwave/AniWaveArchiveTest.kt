// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class AniWaveArchiveTest {
    @Test fun onlyVerifiedSubbedArchiveRowsCanUseTheAlternatePlayer() = runBlocking {
        for (entry in AniWaveArchive.entries) {
            val episode = "https://aniwave.si/${entry.slug}-episode-1-english-subbed/"
            val html = """<main class="aw-series"><div class="aws-summary"><h1>${entry.title}</h1></div>
                <dl class="aws-facts"><div><dt>Type</dt><dd>Anime</dd></div><div><dt>Released</dt><dd>${entry.year}</dd></div></dl>
                <div class="aws-episodes"><a class="aws-episode" data-number="1" href="$episode"
                title="${entry.title} Episode 1 English Subbed">1</a></div></main>"""
            val legacy = requireNotNull(AniWaveCatalog("https://aniwave.si") { html }.detail(entry.series))
            val name = if (entry == AniWaveArchive.CHUHAI) "Unknown" else entry.aliases[1]
            val record = AniWaveCxDetail(
                AniWaveCxCard(entry.id, name, entry.watch, null, "TV", null, listOf(name)),
                null, null, null, emptyList(), null,
                if (entry == AniWaveArchive.CHUHAI) emptyList() else listOf(AniWaveCxEpisode(1, null, null, null, null)),
                malId = entry.malId,
            )
            assertEquals(1, entry.align(legacy, record)?.episodes?.single()?.number)
            assertNull(entry.align(legacy, record.copy(malId = 1)))
            assertNull(entry.align(legacy.copy(year = 1990), record))
            assertNull(entry.align(legacy.copy(episodes = listOf(legacy.episodes.single().copy(dubbed = true))), record))
            assertNull(entry.align(legacy.copy(episodes = listOf(legacy.episodes.single().copy(number = 9))), record))
        }
    }

    @Test(timeout = 180_000) fun searchToSubbedPlaylist() {
        assumeTrue(System.getenv("ANIMATINEE_ARCHIVE_LIVE") == "1")
        val client = OkHttpClient()
        runBlocking {
            val provider = AniWaveProvider()
            for (entry in AniWaveArchive.entries) {
                val card = provider.search(entry.aliases.first()).single { it.url == entry.series }
                val show = provider.load(card.url) as AnimeLoadResponse
                assertEquals("R+", show.contentRating)
                assertNotNull(show.score)
                assertTrue(show.actors.orEmpty().any { !it.voiceActor?.name.isNullOrBlank() })
                val episodes = show.episodes.values.flatten()
                assertEquals((1..8).toList(), episodes.map { it.episode }.sortedBy { it })
                assertTrue(episodes.all { it.data.contains("#aniwave-sub=") })
                val first = episodes.single { it.episode == 1 }
                for (bookmark in listOf(first.data, first.data.substringBefore('#'), episodes.single { it.episode == 8 }.data)) {
                    val links = mutableListOf<ExtractorLink>()
                    assertTrue(provider.loadLinks(bookmark, false, {}, links::add))
                    val link = links.first { it.name.contains("Subbed") }
                    val request = Request.Builder().url(link.url)
                    link.headers.forEach { (key, value) -> request.header(key, value) }
                    if (link.referer.isNotBlank()) request.header("Referer", link.referer)
                    client.newCall(request.build()).execute().use {
                        assertTrue(it.isSuccessful && it.peekBody(32).string().startsWith("#EXTM3U"))
                    }
                }
            }
        }
    }
}
