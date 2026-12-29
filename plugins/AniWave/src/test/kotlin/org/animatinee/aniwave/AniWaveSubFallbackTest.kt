// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveSubFallbackTest {
    private val title = "Solo Leveling Season 2: Arise from the Shadow"
    private val series = "https://aniwave.si/series/solo-leveling-season-2-arise-from-the-shadow/"
    private val episode = "https://aniwave.si/solo-leveling-season-2-arise-from-the-shadow-episode-13-english-subbed/"
    private val player = "https://www.blogger.com/video.g?token=fixture"
    private val primary = "https://fixture.googlevideo.com/videoplayback"
    private val cxInfo = "https://aniwave.cx/api-proxy/info/176496?source=anilist"
    private val row = """"id":176496,"title":{"english":"$title"},"format":"TV","year":2025"""
    private val search = """{"data":{"Page":{"media":[{$row}]}}}"""
    private val info = """{"status":"success","data":{$row,"episodes":[{"episodeNumber":13,"title":"On to the Next Target"}]}}"""
    private val legacy = """<div class="postbody"><div class="bigcontent"><div class="infox">
        <h1 class="entry-title">$title</h1><div class="spe"><span><b>Released:</b> 2025</span><span><b>Type:</b> Anime</span>
        </div></div></div><div class="eplister"><ul><li><a href="$episode"><div class="epl-num">13</div>
        <div class="epl-title">$title Episode 13 English Subbed</div></a></li></ul></div></div>"""

    private fun watch(host: String = player) = """<article><div class="ts-breadcrumb"><span itemprop="itemListElement">
        <a href="$series">$title</a></span></div><div class="megavid"><div class="mvelement">
        <h1 class="entry-title">$title Episode 13 English Subbed</h1><div class="naveps"><div class="nvsc">
        <a href="$series">All Episodes</a></div></div></div></div></article><div id="pembed"><iframe src="$host"></iframe></div>"""

    private fun bloggerPage(): String {
        val formats = """{"streamingData":{"formats":[{"mimeType":"video/mp4","audioChannels":2,"height":720,"url":"$primary"}]}}"""
        val quoted = ObjectMapper().writeValueAsString(formats)
        val payload = "%.@.null,null,null,null,null,null,null,[1,null,[],null,null,null,false,$quoted]]"
        return """<c-wiz data-p="${payload.replace("\"", "&quot;")}"></c-wiz>"""
    }

    private fun cxResult(id: Int, number: Int, dub: Boolean): AniWaveCxOptions {
        assertEquals(176496, id)
        assertEquals(13, number)
        assertFalse("A subbed bookmark must never request dubbed audio", dub)
        return AniWaveCxOptions(
            listOf(AniWaveCxStream("https://media.test/sub.m3u8", "MyCloud", "Auto")),
            listOf(AniWaveCxSubtitle("https://media.test/sub.vtt", "English")),
        )
    }

    private suspend fun savedSubBookmark(): String {
        var detailRequests = 0
        var searches = 0
        val provider = AniWaveProvider({ url ->
            when (url) {
                series -> legacy
                cxInfo -> { detailRequests++; info }
                else -> error("Unexpected fixture URL")
            }
        }, { _, body ->
            if (body.contains(""""search"""")) {
                searches++
                throw IOException("Title search unavailable")
            }
            """{"data":{"Media":{"id":176496,"format":"TV","title":{"english":"$title"},
                "description":"Fixture synopsis","relations":{"edges":[]},"recommendations":{"nodes":[]}}}}"""
        })
        val show = provider.load(series) as AnimeLoadResponse
        val saved = show.episodes.getValue(DubStatus.Subbed).single()
        assertEquals(13, saved.episode)
        assertTrue(saved.data.startsWith("$episode#aniwave-sub="))
        assertEquals(1, detailRequests)
        assertEquals(0, searches)
        return saved.data
    }

    @Test fun soloBookmarkEnrichedDuringSearchOutagePlaysTheExactSubAfterRestartWithSiOffline() = runBlocking {
        val bookmark = savedSubBookmark()
        val cold = AniWaveProvider({ url ->
            assertEquals(episode, url)
            throw IOException("Offline")
        }, { _, _ -> error("Saved match must not search again") }) { id, ep, dub, _, _ -> cxResult(id, ep, dub) }
        val links = mutableListOf<ExtractorLink>()
        val captions = mutableListOf<SubtitleFile>()
        assertTrue(cold.loadLinks(bookmark, false, { captions += it }, { links += it }))
        assertTrue(links.single().name.contains("Subbed"))
        assertEquals("https://media.test/sub.m3u8", links.single().url)
        assertEquals("English", captions.single().lang)
        assertEquals("https://media.test/sub.vtt", captions.single().url)
    }

    @Test fun oldBareBookmarkEmitsOriginalBeforeTheBackupLookupFinishes() = runBlocking {
        val primarySent = CompletableDeferred<Unit>()
        val fetched = mutableListOf<String>()
        val provider = AniWaveProvider({ url ->
            fetched += url
            when (url) {
                episode -> watch()
                player -> bloggerPage()
                series -> { primarySent.await(); legacy }
                cxInfo -> info
                else -> error("Unexpected fixture URL")
            }
        }, { _, _ -> search }) { id, ep, dub, _, _ -> cxResult(id, ep, dub) }
        val links = mutableListOf<ExtractorLink>()
        val captions = mutableListOf<SubtitleFile>()
        withTimeout(5_000) {
            assertTrue(provider.loadLinks(episode, false, { captions += it }, {
                links += it
                if (it.url == primary) primarySent.complete(Unit)
            }))
        }
        assertEquals(listOf(primary, "https://media.test/sub.m3u8"), links.map { it.url })
        assertEquals("https://media.test/sub.vtt", captions.single().url)
        assertEquals(1, fetched.count { it == episode })
    }

    @Test fun coldBareSoloEpisodeFindsTheExactSubAndCaptionsWhenTitleSearchIsDown() = runBlocking {
        var detailRequests = 0
        var searches = 0
        val provider = AniWaveProvider({ url ->
            when (url) {
                episode -> watch("https://unsupported.test/iframe")
                series -> legacy
                cxInfo -> { detailRequests++; info }
                else -> error("Unexpected fixture URL")
            }
        }, { _, _ -> searches++; throw IOException("Title search unavailable") }) { id, ep, dub, name, _ ->
            assertEquals(title, name)
            cxResult(id, ep, dub)
        }
        val links = mutableListOf<ExtractorLink>()
        val captions = mutableListOf<SubtitleFile>()
        assertTrue(provider.loadLinks(episode, false, { captions += it }, { links += it }))
        assertEquals("https://media.test/sub.m3u8", links.single().url)
        assertEquals("https://media.test/sub.vtt", captions.single().url)
        assertEquals("English", captions.single().lang)
        assertEquals(1, detailRequests)
        assertEquals(0, searches)
    }

    @Test fun episodeFourRejectsAPageForThreeAndKeepsItsExactSavedFallback() = runBlocking {
        val four = episode.replace("episode-13", "episode-4")
        val bookmark = savedSubBookmark().replace("episode-13", "episode-4").replace("/ep-13", "/ep-4")
        val three = episode.replace("episode-13", "episode-3")
        val previousHeading = watch().replace("Episode 13", "Episode 3")
        val wrongCanonical = """<head><link rel="canonical" href="$three"></head>""" + watch().replace("Episode 13", "Episode 4")
        for (page in listOf(previousHeading, wrongCanonical)) {
            val provider = AniWaveProvider({ url ->
                assertEquals("Only the requested watch page should be fetched", four, url)
                page
            }, { _, _ -> error("A different page must never be used to discover a fallback") }) { id, number, dub, _, _ ->
                assertEquals(176496, id)
                assertEquals(4, number)
                assertFalse(dub)
                AniWaveCxOptions(listOf(AniWaveCxStream("https://media.test/four.m3u8", "Test", "Auto")))
            }
            val links = mutableListOf<ExtractorLink>()
            assertTrue(provider.loadLinks(bookmark, false, {}, { links += it }))
            assertEquals(listOf("https://media.test/four.m3u8"), links.map { it.url })
            assertThrows(ErrorLoadingException::class.java) {
                runBlocking { provider.loadLinks(four, false, {}, { error("Wrong episode published") }) }
            }
        }
    }

    @Test fun watchIdentityKeepsFractionalSpecialsAndPagesWithoutANumber() = runBlocking {
        val special = episode.replace("episode-13", "episode-3.5")
        for (heading in listOf("Episode 3.5 English Subbed", "Bonus Episode")) {
            val provider = AniWaveProvider({ url ->
                when (url) {
                    special -> watch().replace("Episode 13 English Subbed", heading)
                    player -> bloggerPage()
                    else -> error("Unexpected request")
                }
            }, { _, _ -> error("No alternate season match") })
            val links = mutableListOf<ExtractorLink>()
            assertTrue(provider.loadLinks(special, false, {}, { links += it }))
            assertEquals(listOf(primary), links.map { it.url })
        }
    }

    @Test fun unknownSeriesKeepsItsLegacyPlayerDuringSearchOutageAndUnverifiedParentsNeverSearch() = runBlocking {
        fun unknown(value: String) = value.replace("solo-leveling-season-2-arise-from-the-shadow", "fixture-academy-season-2")
            .replace(title, "Fixture Academy Season 2")
        val unknownWatch = unknown(watch())
        for (article in listOf(unknownWatch, unknownWatch.replace("English Subbed", ""))) {
            val hasEdition = article.contains("English Subbed")
            var lookups = 0
            val provider = AniWaveProvider({ url ->
                when (url) {
                    unknown(episode) -> article
                    player -> bloggerPage()
                    unknown(series) -> unknown(legacy)
                    else -> error("Unexpected fixture URL")
                }
            }, { _, _ -> lookups++; throw IOException("Offline") }) { _, _, _, _, _ -> error("No verified alternative") }
            val links = mutableListOf<ExtractorLink>()
            assertTrue(provider.loadLinks(unknown(episode), false, {}, { links += it }))
            assertEquals(listOf(primary), links.map { it.url })
            assertEquals(if (hasEdition) 1 else 0, lookups)
        }
    }

    @Test fun missingSubNeverRequestsDubAndCancellationPropagates() {
        val bookmark = runBlocking { savedSubBookmark() }
        var attempts = 0
        val empty = AniWaveProvider({ throw IOException("Offline") }, { _, _ -> error("Unexpected search") }) { _, _, dub, _, _ ->
            assertFalse(dub); attempts++; AniWaveCxOptions()
        }
        assertThrows(ErrorLoadingException::class.java) { runBlocking { empty.loadLinks(bookmark, false, {}, {}) } }
        assertEquals(1, attempts)
        val cancelled = AniWaveProvider({ throw IOException("Offline") }, { _, _ -> error("Unexpected search") }) { _, _, _, _, _ ->
            throw CancellationException("Playback cancelled")
        }
        assertThrows(CancellationException::class.java) { runBlocking { cancelled.loadLinks(bookmark, false, {}, {}) } }
    }
}
