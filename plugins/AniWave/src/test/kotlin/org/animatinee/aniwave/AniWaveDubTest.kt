// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AniWaveDubTest {
    private val base = "https://aniwave.test"

    private fun card(id: String, title: String, badge: String) = """
        <article class="bs"><div class="bsx"><a href="/series/$id/">
        <div class="typez">Anime</div><span class="sb">$badge</span>
        <div class="tt"><h2>$title</h2></div></a></div></article>
    """

    @Test
    fun catalogUsesEditionAndBadgeWithoutGuessingFromSearchTerms() = runBlocking {
        val html = """<div class="postbody"><div class="listupd">
            ${card("a", "Solo Leveling Season 2 (Dub)", "")}
            ${card("b", "Another Show", "Dub")}
            ${card("c", "Dubious", "")}
            ${card("d", "Another Show (Spanish Dub)", "Dub")}
            ${card("e", "Dubious Adventures", "Sub")}
            </div></div>"""
        val catalog = AniWaveCatalog(base) { html }
        assertEquals(listOf(true, true, null, null, false), catalog.search("Dub").map { it.dubbed })
    }

    @Test
    fun episodeAudioOverridesSeriesEditionAndMixedSeriesKeepsBothGroups() = runBlocking {
        val names = listOf(
            "Solo Leveling Season 2 (Dub) Episode 5 English Subbed",
            "Solo Leveling Season 2 (Spanish Dub) Episode 4",
            "Solo Leveling Season 2 Episode 3 English Dubbed",
            "Episode 2",
            "Solo Leveling Season 2 (Dub) Episode 1",
        )
        val entries = names.mapIndexed { i, name ->
            """<li><a href="/episode-${5 - i}/"><span class="epl-num">${5 - i}</span>
               <span class="epl-title">$name</span></a></li>"""
        }.joinToString("")
        val html = """<div class="postbody"><div class="bigcontent"><div class="infox">
            <h1 class="entry-title">Solo Leveling Season 2 (Dub)</h1>
            <div class="spe"><span><b>Type:</b> Anime</span></div></div></div>
            <div class="eplister"><ul>$entries</ul></div></div>"""
        val detail = requireNotNull(AniWaveCatalog(base) { html }.detail("$base/series/solo-dub/"))
        assertEquals(listOf(true, true, true, null, false), detail.episodes.map { it.dubbed })
        assertNull(detail.card.dubbed)
    }
}
