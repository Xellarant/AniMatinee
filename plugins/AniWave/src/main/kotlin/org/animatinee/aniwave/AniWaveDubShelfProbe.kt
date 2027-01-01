// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

/** Require one positive on a real aired episode; rotate bounded samples on later attempts. */
internal class AniWaveDubShelfProbe(private val audio: suspend (Int, Int) -> AniWaveCxAudio?) {
    private val cursors = LinkedHashMap<Int, Int>()

    suspend fun verify(detail: AniWaveCxDetail): Boolean {
        val episodes = detail.episodes
        val ordered = (listOfNotNull(episodes.firstOrNull(), episodes.lastOrNull(), episodes.getOrNull(episodes.size / 2)) + episodes)
            .map { it.number }.filter { it > 0 }.distinct()
        if (ordered.isEmpty()) return false
        val start = synchronized(cursors) {
            val offset = cursors.getOrDefault(detail.card.id, 0) % ordered.size
            cursors[detail.card.id] = (offset + minOf(3, ordered.size)) % ordered.size
            if (cursors.size > 256) cursors.remove(cursors.keys.first())
            offset
        }
        return (0 until minOf(3, ordered.size)).any {
            audio(detail.card.id, ordered[(start + it) % ordered.size])?.dub == true
        }
    }
}
