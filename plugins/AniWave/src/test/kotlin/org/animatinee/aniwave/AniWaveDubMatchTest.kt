// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class AniWaveDubMatchTest {
    private val seriesUrl = "https://aniwave.si/series/dragon-ball-daima-dub/"
    private val watchUrl = "https://aniwave.si/dragon-ball-daima-dub-episode-2/"
    private val sourceEpisode = AniWaveEpisode(watchUrl, 2, "Dragon Ball Daima (Dub) Episode 2", null, true)
    private val legacy = AniWaveDetail(
        AniWaveCard("Dragon Ball Daima (Dub)", seriesUrl, null, AniWaveKind.ANIME, true),
        null, 2024, emptyList(), listOf(sourceEpisode),
    )
    private val card = AniWaveCxCard(
        170083, "Dragon Ball DAIMA", "https://aniwave.cx/watch/dragon-ball-daima-170083/ep-1",
        null, "TV", 2024, emptyList(),
    )
    private val dubEpisode = AniWaveCxEpisode(2, null, null, null, null)
    private val target = AniWaveCxDetail(card, null, null, 2024, emptyList(), null, listOf(dubEpisode))

    @Test fun exactPublishedIdentityAndNumberSurviveDifferentOrder() = runBlocking {
        var searches = 0
        var details = 0
        val unordered = target.copy(episodes = listOf(dubEpisode.copy(number = 7), dubEpisode))
        val match = AniWaveDubMatch({ query ->
            searches++
            assertEquals("Dragon Ball Daima", query)
            listOf(card)
        }, { url ->
            details++
            assertEquals(card.url, url)
            unordered
        })
        assertEquals(unordered, match.series(legacy))
        assertEquals(unordered, match.series(legacy))
        assertEquals(dubEpisode, match.episode(legacy, sourceEpisode, unordered))
        assertEquals(1, searches)
        assertEquals(1, details)
    }

    @Test fun localizedAliasMustMatchTheCompleteTitle() = runBlocking {
        val source = legacy.copy(card = legacy.card.copy(title = "Solo Leveling Season 2: Arise from the Shadow (Dub)"), year = 2025)
        val localized = card.copy(
            title = "Ore dake Level Up na Ken", year = 2025,
            aliases = listOf("Solo Leveling Season 2 -Arise from the Shadow-"),
        )
        fun lookup(candidate: AniWaveCxCard) = AniWaveDubMatch({ listOf(candidate) }, { target.copy(card = candidate, year = 2025) })
        assertEquals(localized, lookup(localized).series(source)?.card)
        assertNull(lookup(localized.copy(aliases = listOf("Solo Leveling Season 2"))).series(source))
        assertNull(lookup(localized.copy(title = "Ore dake Level Up na Ken Season 3")).series(source))
    }

    @Test fun contradictoryOrAmbiguousIdentityNeverSubstitutesAnotherShow() = runBlocking {
        fun lookup(vararg candidates: AniWaveCxCard) = AniWaveDubMatch({ candidates.toList() }, { target })
        assertNull(lookup(card, card.copy(id = 2)).series(legacy))
        assertNull(lookup(card.copy(year = 2023)).series(legacy))
        assertNull(lookup(card.copy(format = "MOVIE")).series(legacy))
        assertNull(lookup(card.copy(title = "Dragon Ball Daima: Special", aliases = listOf(card.title))).series(legacy))
        assertNull(lookup(card.copy(title = "DAIMA (French Dub)", aliases = listOf(card.title))).series(legacy))
        assertNull(AniWaveDubMatch({ listOf(card) }, { target.copy(year = 2022) }).series(legacy))
        assertNull(AniWaveDubMatch({ listOf(card) }, { target.copy(card = card.copy(id = 2)) }).series(legacy))
        val guarded = AniWaveDubMatch({ throw AssertionError("Unexpected search") }, { throw AssertionError("Unexpected detail") })
        assertNull(guarded.series(legacy.copy(year = null)))
        assertNull(guarded.series(legacy.copy(card = legacy.card.copy(title = "Dragon Ball Daima (French Dub)"))))
        assertNull(guarded.series(legacy.copy(card = legacy.card.copy(title = "Dragon Ball Daima (Sub)"))))
        assertNull(guarded.series(legacy.copy(card = legacy.card.copy(dubbed = false))))
        assertNull(guarded.series(legacy.copy(card = legacy.card.copy(kind = AniWaveKind.OVA))))
    }

    @Test fun releaseMustOfferOneExplicitRegularEpisodeWithTheSameNumber() {
        val match = AniWaveDubMatch({ emptyList() }, { null })
        fun lookup(ep: AniWaveEpisode) = match.episode(legacy.copy(episodes = listOf(ep)), ep, target)
        assertNull(lookup(sourceEpisode.copy(number = null)))
        assertNull(lookup(sourceEpisode.copy(title = "Dragon Ball Daima (Dub) Episode 2.5")))
        assertNull(lookup(sourceEpisode.copy(title = "Dragon Ball Daima (Dub) Episode 2 Recap")))
        assertNull(lookup(sourceEpisode.copy(title = "Another show Episode 2")))
        assertNull(lookup(sourceEpisode.copy(title = "Dragon Ball Daima (Dub) Episode 3")))
        assertNull(lookup(sourceEpisode.copy(dubbed = false)))
        assertNull(match.episode(legacy, sourceEpisode, target.copy(episodes = emptyList())))
        assertNull(match.episode(legacy, sourceEpisode, target.copy(episodes = listOf(dubEpisode.copy(title = "Special Episode 1")))))
        assertNull(match.episode(legacy, sourceEpisode, target.copy(episodes = listOf(dubEpisode, dubEpisode))))
        val ambiguous = legacy.copy(episodes = listOf(sourceEpisode, sourceEpisode.copy(url = watchUrl + "other")))
        assertNull(match.episode(ambiguous, sourceEpisode, target))
    }

    @Test fun savedWatchPageNeedsAnExplicitDubHeadingAndOneCorrespondingParent() {
        val match = AniWaveDubMatch({ emptyList() }, { null })
        fun html(heading: String, links: String) = """
            <article><div class="epheader"><h1 class="entry-title">$heading</h1>
            <div class="entry-info">$links</div></div></article>
            <aside><a href="$seriesUrl">Dragon Ball Daima (Dub)</a></aside>
        """.trimIndent()
        val link = """<a href="$seriesUrl">Dragon Ball Daima (Dub)</a>"""
        val heading = "Dragon Ball Daima (Dub) Episode 2"
        assertEquals(AniWaveSavedEpisode(seriesUrl, 2), match.parentSeries(watchUrl, html(heading, link)))
        assertNull(match.parentSeries(watchUrl, html(heading, "")))
        assertNull(match.parentSeries(watchUrl, html("Dragon Ball Daima (Sub) Episode 2", link)))
        assertNull(match.parentSeries(watchUrl, html("$heading.5", link)))
        assertNull(match.parentSeries(watchUrl, html(heading, link.replace("aniwave.si", "example.com"))))
        assertNull(match.parentSeries(watchUrl, html(heading, link + link.replace("-dub/", "-other/"))))
        assertNull(match.parentSeries(watchUrl.replace("aniwave.si", "example.com"), html(heading, link)))
    }

    @Test fun temporaryFailureCanRecoverAndCancellationPropagates() {
        var calls = 0
        val match = AniWaveDubMatch({
            if (++calls == 1) throw IOException("Offline")
            listOf(card)
        }, { target })
        runBlocking {
            assertNull(match.series(legacy))
            assertEquals(target, match.series(legacy))
        }
        val cancelled = AniWaveDubMatch({ throw CancellationException("cancel") }, { target })
        assertThrows(CancellationException::class.java) { runBlocking { cancelled.series(legacy) } }
    }
}
