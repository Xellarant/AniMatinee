// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import org.jsoup.Jsoup

/** Optional title metadata only. Never changes catalog IDs, editions or episode availability. */
internal class AniWaveDescriptions(
    private val origin: String,
    private val postJson: suspend (String, String) -> String,
) {
    private data class Metadata(val title: String?, val format: String?, val plot: String?, val prequel: Int?)
    private data class Cached(val time: Long, val metadata: Metadata)
    private val cache = LinkedHashMap<Int, Cached>(16, 0.75f, true)
    private val mapper = ObjectMapper()

    suspend fun resolve(id: Int, original: String?): String? {
        val supplied = meaningful(original)
        if (supplied != null && !seasonNote(supplied)) return supplied
        var metadata = metadata(id) ?: return supplied
        val plot = meaningful(metadata.plot) ?: supplied
        if (plot != null && !seasonNote(plot)) return plot
        val seen = mutableSetOf(id)
        repeat(2) {
            if (metadata.format !in SERIES_FORMATS) return plot
            val parentId = metadata.prequel?.takeIf(seen::add) ?: return plot
            metadata = metadata(parentId) ?: return plot
            val background = meaningful(metadata.plot)
            val title = metadata.title
            if (metadata.format in SERIES_FORMATS && title != null && background != null && !seasonNote(background)) {
                return listOfNotNull(plot, "Series background ($title):\n$background").joinToString("\n\n")
            }
        }
        return plot
    }

    private suspend fun metadata(id: Int): Metadata? {
        synchronized(cache) {
            cache[id]?.takeIf { System.nanoTime() - it.time < TimeUnit.MINUTES.toNanos(15) }?.let { return it.metadata }
        }
        val result = try {
            val request = mapper.createObjectNode().apply {
                put("query", QUERY)
                putObject("variables").put("id", id)
            }
            val node = mapper.readTree(postJson("$origin/api/anilist", request.toString()))?.at("/data/Media") ?: return null
            if (node.path("id").takeIf { it.isIntegralNumber && it.canConvertToInt() }?.intValue() != id) return null
            val parents = node.path("relations").path("edges").filter { edge ->
                edge.path("relationType").asText() == "PREQUEL" && edge.path("node").path("type").asText() == "ANIME" &&
                    edge.path("node").path("format").asText() in SERIES_FORMATS
            }.mapNotNull { edge ->
                edge.path("node").path("id").takeIf { it.isIntegralNumber && it.canConvertToInt() }?.intValue()?.takeIf { it > 0 }
            }.distinct()
            Metadata(node.path("title").plain("english") ?: node.path("title").plain("romaji"),
                node.plain("format"), node.plain("description"), parents.singleOrNull())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A metadata outage must not prevent the original title and episodes from loading.
            return null
        }
        synchronized(cache) {
            cache[id] = Cached(System.nanoTime(), result)
            if (cache.size > 48) cache.remove(cache.keys.first())
        }
        return result
    }

    private fun JsonNode.plain(field: String): String? = get(field)?.takeIf { it.isTextual }?.textValue()?.let {
        Jsoup.parseBodyFragment(it).text().trim().ifEmpty { null }
    }

    private fun meaningful(value: String?): String? = value?.trim()?.takeIf {
        it.isNotEmpty() && it.trimEnd('.', '!').lowercase() !in PLACEHOLDERS
    }

    private fun seasonNote(value: String) = value.length <= 240 && SEASON_NOTE.containsMatchIn(value)

    private companion object {
        val SERIES_FORMATS = setOf("TV", "TV_SHORT")
        val PLACEHOLDERS = setOf("no plot found", "no synopsis available", "no description available", "n/a", "tba", "unknown")
        val SEASON_NOTE = Regex("""(?i)^(?:(?:the\s+)?(?:first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|\d+(?:st|nd|rd|th))\s+(?:season|part)\s+of\b|(?:sequel|continuation)\s+to\b)""")
        val QUERY = """
            query (${'$'}id: Int!) {
              Media(id: ${'$'}id, type: ANIME) {
                id format title { english romaji } description(asHtml: false)
                relations { edges { relationType node { id type format } } }
              }
            }
        """.trimIndent()
    }
}
