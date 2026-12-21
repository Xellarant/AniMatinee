// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jsoup.Jsoup

/** Optional title metadata only. Never changes catalog IDs, editions or episode availability. */
internal class AniWaveDescriptions(
    private val origin: String,
    private val clock: () -> Long = ::aniWaveElapsedMillis,
    private val postJson: suspend (String, String) -> String,
) {
    private data class Metadata(val title: String?, val format: String?, val plot: String?, val prequel: Int?)
    private data class Cached(val time: Long, val metadata: Metadata)
    private val cache = LinkedHashMap<Int, Cached>(16, 0.75f, true)
    private data class Failed(val until: Long, val failures: List<AniWaveFailure>, val allowStale: Boolean)
    private val failed = LinkedHashMap<Int, Failed>()
    private val requestLock = Mutex()
    private val mapper = ObjectMapper()

    fun diagnostics(): List<AniWaveFailure> = synchronized(cache) {
        (failed.values.flatMap { it.failures } + cache.values.filter { meaningful(it.metadata.plot) == null }.map {
            AniWaveFailure.at(AniWaveStage.METADATA, "$origin/api/anilist", AniWaveProblem.METADATA_MISSING, 200)
        }).distinct()
    }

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

    private suspend fun metadata(id: Int): Metadata? = requestLock.withLock {
        val now = clock()
        val previous = synchronized(cache) { cache[id] }
        if (previous != null && (now - previous.time).coerceAtLeast(0) < TimeUnit.MINUTES.toMillis(15)) {
            return@withLock previous.metadata
        }
        val stale = previous?.takeIf { (now - it.time).coerceAtLeast(0) < TimeUnit.HOURS.toMillis(24) }?.metadata
        val cooling = synchronized(cache) { failed[id]?.takeIf { it.until > now } }
        if (cooling != null) return@withLock if (cooling.allowStale) stale else null
        val url = "$origin/api/anilist"
        val result = try {
            val request = mapper.createObjectNode().apply {
                put("query", QUERY)
                putObject("variables").put("id", id)
            }
            val json = aniWaveFetch(AniWaveStage.METADATA, url) { postJson(url, request.toString()) }
            val root = try { mapper.readTree(json) } catch (_: Exception) {
                throw AniWaveRequestException(AniWaveFailure.at(AniWaveStage.METADATA, url, AniWaveProblem.INVALID))
            }
            val node = root?.at("/data/Media")
            if (root?.path("errors")?.let { it.isArray && !it.isEmpty } == true || node == null || node.isMissingNode || node.isNull) {
                throw AniWaveRequestException(AniWaveFailure.at(AniWaveStage.METADATA, url,
                    AniWaveProblem.METADATA_MISSING, 200, aniWaveResponseHint(200, null, json)))
            }
            if (node.path("id").takeIf { it.isIntegralNumber && it.canConvertToInt() }?.intValue() != id) {
                throw AniWaveRequestException(AniWaveFailure.at(AniWaveStage.METADATA, url, AniWaveProblem.METADATA_ID))
            }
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
        } catch (error: Exception) {
            // A metadata outage must not prevent the original title and episodes from loading.
            val failures = (error as? AniWaveRequestException)?.failures?.map { it.forMetadata() } ?: listOf(
                AniWaveFailure.at(AniWaveStage.METADATA, url, AniWaveProblem.INVALID))
            val seconds = failures.last().retrySeconds ?: 60
            val allowStale = failures.last().problem in setOf(AniWaveProblem.HTTP, AniWaveProblem.DNS,
                AniWaveProblem.CONNECTION, AniWaveProblem.TIMEOUT) || failures.last().hint == AniWaveResponseHint.SERVICE_DISABLED
            synchronized(cache) {
                failed[id] = Failed(aniWaveDeadline(clock(), seconds.coerceAtLeast(1)), failures, allowStale)
                if (failed.size > 48) failed.remove(failed.keys.first())
            }
            return@withLock if (allowStale) stale else null
        }
        synchronized(cache) {
            cache[id] = Cached(clock(), result)
            failed.remove(id)
            if (cache.size > 48) cache.remove(cache.keys.first())
        }
        result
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
