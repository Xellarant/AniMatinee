// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

// These specific archive editions have different names (or no title) in autocomplete.
// Keep the archive bookmark and sub edition. The player checks episode and audio at play time.
internal enum class AniWaveArchive(
    val slug: String, val title: String, val year: Int, val id: Int, val malId: Int, vararg val aliases: String,
) {
    CHUHAI("chuhai-lips-uncensored", "Chuhai Lips [UNCENSORED]", 2025, 186789, 61023,
        "Chuhai Lips", "Chuhai Lips: Canned Flavor of Married Women", "Hitozuma no Kuchibiru wa Kan Chuuhai no Aji ga Shite"),
    ANDROID("does-it-count-if-you-lose-your-innocence-to-an-android-uncensored",
        "Does It Count If You Lose Your Innocence to an Android? (Uncensored)", 2026, 192867, 61694,
        "Does It Count If You Lose Your Innocence to an Android?", "Does It Count if You Lose Your Virginity to an Android?",
        "Android wa Keiken Ninzuu ni Hairimasu ka??", "hanisuka");

    val series = "https://aniwave.si/series/$slug/"
    val watch = "https://aniwave.cx/watch/$id/ep-1"

    fun matches(query: String): Boolean {
        val term = query.trimEnd('?')
        return term.length >= 5 && (aliases.toList() + title).any { it.contains(term, ignoreCase = true) }
    }

    fun align(legacy: AniWaveDetail, record: AniWaveCxDetail): AniWaveCxDetail? {
        if (legacy.card.url != series || legacy.card.title != title || legacy.year != year ||
            record.card.id != id || record.malId != malId || (record.year != null && record.year != year) ||
            record.card.title !in aliases && !(this == CHUHAI && record.card.title == "Unknown")
        ) return null
        val episodes = legacy.episodes.mapNotNull { ep ->
            val n = ep.number ?: return@mapNotNull null
            if (n !in 1..8 || ep.dubbed != false || ep.url != "https://aniwave.si/$slug-episode-$n-english-subbed/" ||
                ep.title != "$title Episode $n English Subbed") return@mapNotNull null
            // Chuhai has an ID and working player, but no catalog episode rows. Only use actual archive rows.
            if (this == CHUHAI && record.episodes.isEmpty()) AniWaveCxEpisode(n, null, null, null, null)
            else record.episodes.singleOrNull { it.number == n }
        }
        if (episodes.isEmpty()) return null
        return record.copy(card = record.card.copy(title = title, year = year), year = year, episodes = episodes)
    }
}
