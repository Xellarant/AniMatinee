// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveDubGapTest {
    private data class Season(val title: String, val slug: String, val id: Int) {
        fun series(dub: Boolean) = "https://aniwave.si/series/$slug${if (dub) "-dub" else ""}/"
        fun episode(n: Int, dub: Boolean) = "https://aniwave.si/$slug" +
            if (dub) "-dub-episode-$n-english-dubbed/" else "-episode-$n-english-subbed/"
        fun identity(name: String = title) = """"id":$id,"title":{"english":"$name"},"format":"TV","year":2025"""
    }

    private val solo = Season("Solo Leveling Season 2: Arise from the Shadow", "solo-leveling-season-2-arise-from-the-shadow", 176496)
    private val other = Season("Fixture Academy Season 2", "fixture-academy-season-2", 444444)
    private val blogger = "https://www.blogger.com/video.g?token=fixture"
    private val legacyStream = "https://fixture.googlevideo.com/videoplayback"
    private val legacyPoster = "https://aniwave.si/wp-content/uploads/2025/01/series.jpg"

    private fun page(season: Season, numbers: List<Int>, dub: Boolean = true): String {
        val name = if (dub) "${season.title} (Dub)" else season.title
        val edition = if (dub) "English Dubbed" else "English Subbed"
        val rows = numbers.asReversed().joinToString("") { n ->
            """<li><a href="${season.episode(n, dub)}"><div class="epl-num">$n</div>
                <div class="epl-title">$name Episode $n $edition</div></a></li>"""
        }
        return """<div class="postbody"><div class="bigcontent"><div class="thumb"><img src="$legacyPoster"></div>
            <div class="infox"><h1 class="entry-title">$name</h1>
            <div class="spe"><span><b>Released:</b> 2025</span><span><b>Type:</b> Anime</span></div></div></div>
            <div class="eplister"><ul>$rows</ul></div></div>"""
    }

    private fun details(
        season: Season, published: List<Int>, name: String = season.title,
        future: Int? = null, episodeTitles: Map<Int, String> = emptyMap(), missingStill: Int? = null,
    ): String {
        val rows = published.joinToString(",") { n ->
            val date = if (n == future) "2099-01-01" else "2025-01-01"
            val title = episodeTitles[n] ?: "Episode $n"
            val thumbnail = if (n == missingStill) "null" else "\"/i/e/fixture-$n.jpg\""
            """{"episodeNumber":$n,"title":"$title","airDate":"$date","synopsis":"Preview $n","thumbnail":$thumbnail}"""
        }
        return """{"status":"success","data":{${season.identity(name)},"totalEpisodes":99,"episodes":[$rows]}}"""
    }

    private fun bloggerPage(): String {
        val formats = """{"streamingData":{"formats":[{"mimeType":"video/mp4","audioChannels":2,"height":720,"url":"$legacyStream"}]}}"""
        val quoted = ObjectMapper().writeValueAsString(formats)
        val payload = "%.@.null,null,null,null,null,null,null,[1,null,[],null,null,null,false,$quoted]]"
        return """<c-wiz data-p="${payload.replace("\"", "&quot;")}"></c-wiz>"""
    }

    private fun fixture(
        season: Season,
        html: String,
        metadata: String,
        reads: MutableList<String>? = null,
        hasDub: suspend (Int, Int, String) -> Boolean = { _, _, _ -> throw AssertionError("Unexpected dub check") },
        play: suspend (Int, Int, Boolean, String, Int?) -> AniWaveCxOptions = { _, _, _, _, _ -> throw AssertionError("Unexpected playback") },
    ) = AniWaveProvider(
        get = { url ->
            reads?.add(url)
            when (url) {
                season.series(true), season.series(false) -> html
                "https://aniwave.cx/api-proxy/info/${season.id}?source=anilist" -> metadata
                season.episode(8, true) -> """<div id="pembed"><iframe src="$blogger"></iframe></div>"""
                blogger -> bloggerPage()
                url.takeIf { it.startsWith("https://aniwaves.stream/search?keyword=") } -> "<div id=\"list-items\"></div>"
                else -> throw AssertionError("Unexpected fixture request: $url")
            }
        },
        postJson = { url, body ->
            reads?.add(url)
            if (body.contains(""""search"""")) {
                """{"data":{"Page":{"media":[{${season.identity()}}]}}}"""
            } else {
                """{"data":{"Media":{"id":${season.id},"format":"TV","title":{"english":"${season.title}"},
                    "description":"Fixture synopsis","relations":{"edges":[]},"recommendations":{"nodes":[]}}}}"""
            }
        },
        hasCxDub = hasDub,
        resolveCx = play,
    )

    @Test fun soloKeepsItsExistingBookmarksAndPlayersAndAddsFivePreviouslyVerifiedEnglishDubs() = runBlocking {
        val originals = (1..8).toList()
        val requests = mutableListOf<Pair<Int, Boolean>>()
        val reads = mutableListOf<String>()
        val metadata = details(solo, (1..13).toList(), missingStill = 7)
        val provider = fixture(solo, page(solo, originals), metadata, reads, play = { id, ep, dub, title, _ ->
            assertEquals(solo.id, id)
            assertEquals(solo.title, title)
            requests += ep to dub
            AniWaveCxOptions(
                listOf(AniWaveCxStream("https://media.test/dub-$ep.m3u8", "Byse", "Auto")),
                listOf(AniWaveCxSubtitle("https://media.test/cc-$ep.vtt", "English")),
            )
        })
        val show = provider.load(solo.series(true)) as AnimeLoadResponse
        assertEquals(
            listOf(
                solo.series(true),
                "https://aniwave.cx/api-proxy/info/176496?source=anilist",
                "https://aniwave.cx/api/anilist",
            ),
            reads,
        )
        assertEquals(legacyPoster, show.posterUrl)
        assertEquals(setOf(DubStatus.Dubbed), show.episodes.keys)
        val episodes = show.episodes.getValue(DubStatus.Dubbed)
        assertEquals((1..13).toList(), episodes.map { it.episode })
        for ((n, item) in originals.zip(episodes)) {
            assertTrue(item.data.startsWith("${solo.episode(n, true)}#aniwave-dub="))
            assertEquals(if (n == 7) legacyPoster else "https://aniwave.cx/i/e/fixture-$n.jpg", item.posterUrl)
        }
        assertTrue(requests.isEmpty())
        val originalSources = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(episodes[7].data, false, {}, { originalSources += it }))
        assertEquals(listOf("https://media.test/dub-8.m3u8", legacyStream), originalSources.map { it.url })
        for (item in episodes.drop(8)) {
            val n = requireNotNull(item.episode)
            assertEquals("Episode $n", item.name)
            assertEquals("Preview $n", item.description)
            assertEquals("https://aniwave.cx/i/e/fixture-$n.jpg", item.posterUrl)
            val links = mutableListOf<ExtractorLink>()
            val captions = mutableListOf<SubtitleFile>()
            assertTrue(provider.loadLinks(item.data, false, { captions += it }, { links += it }))
            assertEquals("https://media.test/dub-$n.m3u8", links.single().url)
            assertEquals("https://media.test/cc-$n.vtt", captions.single().url)
        }
        assertEquals((8..13).map { it to true }, requests)
    }

    @Test fun conflictingEpisodeIdentityKeepsTheOriginalPosterAndWatchUrl() = runBlocking {
        val numbers = listOf(7, 8)
        val html = page(other, numbers).replace("Episode 8 English Dubbed", "Episode 7 English Dubbed")
        val show = fixture(other, html, details(other, numbers)).load(other.series(true)) as AnimeLoadResponse
        val (matched, ambiguous) = show.episodes.getValue(DubStatus.Dubbed)
        assertEquals("https://aniwave.cx/i/e/fixture-7.jpg", matched.posterUrl)
        assertEquals(legacyPoster, ambiguous.posterUrl)
        assertEquals(other.episode(8, true), ambiguous.data)
    }

    @Test fun soloRequiresAnAiredRecordAndAFreshDubSourceAtPlayback() {
        val requests = mutableListOf<Boolean>()
        val originals = (1..8).toList()
        val provider = fixture(solo, page(solo, originals), details(solo, originals + listOf(9, 11, 13), future = 13),
            play = { _, _, dub, _, _ ->
                requests += dub
                if (dub) AniWaveCxOptions() else AniWaveCxOptions(listOf(AniWaveCxStream("https://media.test/sub.m3u8", "Byse", "Auto")))
            })
        val show = runBlocking { provider.load(solo.series(true)) } as AnimeLoadResponse
        val episodes = show.episodes.getValue(DubStatus.Dubbed)
        assertEquals(originals + listOf(9, 11), episodes.map { it.episode })
        assertThrows(ErrorLoadingException::class.java) {
            runBlocking { provider.loadLinks(episodes.last().data, false, {}, { throw AssertionError("Unavailable dub emitted a link") }) }
        }
        assertEquals(listOf(true), requests)
    }

    @Test fun sparseCatalogueChecksOnlyPublishedMissingNumbersAndKeepsIndividualSuccesses() = runBlocking {
        val originals = listOf(1, 3, 5)
        val checks = Collections.synchronizedList(mutableListOf<Int>())
        val metadata = details(other, listOf(1, 2, 3, 5, 8, 11, 13, 14, 15), future = 15,
            episodeTitles = mapOf(13 to "A Special Mission", 14 to "OVA 2"))
        val provider = fixture(other, page(other, originals), metadata,
            hasDub = { id, n, title ->
                assertEquals(other.id, id)
                assertEquals(other.title, title)
                checks += n
                when (n) {
                    2, 13 -> true
                    8 -> false
                    11 -> throw IOException("Publisher unavailable")
                    else -> throw AssertionError("Unexpected episode $n")
                }
            })
        val show = provider.load(other.series(true)) as AnimeLoadResponse
        assertEquals(listOf(1, 2, 3, 5, 13), show.episodes.getValue(DubStatus.Dubbed).map { it.episode })
        assertEquals(listOf(2, 8, 11, 13), checks.sorted())
    }

    @Test fun wrongSeasonSubbedSelectionAmbiguousNumberingAndOversizedGapsLeaveTheOriginalList() = runBlocking {
        val originals = (1..8).toList()
        val near = details(other, (1..13).toList())
        val dubbedPage = page(other, originals)
        val cases = listOf(
            Triple(dubbedPage, details(other, (1..13).toList(), name = "Fixture Academy Season 3"), true),
            Triple(page(other, originals, dub = false), near, false),
            Triple(dubbedPage.replace("Episode 8 English Dubbed", "Episode 7 English Dubbed"), near, true),
            Triple(dubbedPage, details(other, (1..17).toList()), true),
        )
        for ((html, metadata, dub) in cases) {
            val show = fixture(other, html, metadata).load(other.series(dub)) as AnimeLoadResponse
            val edition = if (dub) DubStatus.Dubbed else DubStatus.Subbed
            assertEquals(setOf(edition), show.episodes.keys)
            assertEquals(originals, show.episodes.getValue(edition).map { it.episode })
        }
    }
}
