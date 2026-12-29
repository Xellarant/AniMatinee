// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import com.fasterxml.jackson.databind.ObjectMapper
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

internal enum class AniWaveStage(val label: String) {
    CATALOG("catalog"), WATCH("watch page"), PLAYER("player API"), FRAME("player frame"),
    MANIFEST("HLS playlist"), MEDIA("video segment"), SUBTITLE("subtitle"), METADATA("title metadata"),
}

internal enum class AniWaveProblem(val label: String) {
    HTTP("request rejected"), CONNECTION("connection failed"),
    DNS("hostname lookup failed"), TLS("TLS connection failed"), TIMEOUT("request timed out"),
    ENCRYPTED("encrypted player response"), INVALID("invalid response"), MISMATCH("episode or audio mismatch"),
    UNAVAILABLE("episode or audio unavailable"), NO_SOURCES("no supported sources"),
    METADATA_MISSING("title metadata unavailable"), METADATA_ID("title metadata ID mismatch"),
    CATALOG_MISSING("title/episode details unavailable"),
    NO_DUB("English dub not listed for this episode"), NO_SUB("subbed audio not listed for this episode"),
}

internal enum class AniWaveResponseHint(val label: String) {
    RATE_LIMITED("rate limited"), VERIFICATION("verification response"),
    SERVICE_DISABLED("service temporarily disabled"), GRAPHQL_ERROR("GraphQL error"),
    HTML_ERROR("HTML error response"),
}

internal fun aniWaveRetrySeconds(retryAfter: String?, reset: String?, now: Long): Long? {
    retryAfter?.trim()?.let { value ->
        value.toLongOrNull()?.takeIf { it >= 0 }?.let { return it }
        for (pattern in listOf("EEE, dd MMM yyyy HH:mm:ss zzz", "EEEE, dd-MMM-yy HH:mm:ss zzz", "EEE MMM d HH:mm:ss yyyy")) {
            val seconds = runCatching {
                val parser = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                    isLenient = false
                    set2DigitYearStart(Calendar.getInstance(timeZone, Locale.US).apply {
                        timeInMillis = now
                        add(Calendar.YEAR, -50)
                    }.time)
                }
                val position = ParsePosition(0)
                val date = parser.parse(value, position)?.takeIf { position.index == value.length } ?: return@runCatching null
                val remaining = if (date.time <= now) 0L else {
                    if (now < 0 && date.time > Long.MAX_VALUE + now) return@runCatching null
                    date.time - now
                }
                remaining / 1000 + if (remaining % 1000 > 0) 1 else 0
            }.getOrNull()
            if (seconds != null) return seconds
        }
    }
    return reset?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.let { (it - now / 1000).coerceAtLeast(0) }
}

// Consume only a bounded preview and retain a fixed classification, never its text.
internal fun aniWaveResponseHint(status: Int, mitigation: String?, preview: String): AniWaveResponseHint? {
    val bounded = preview.take(8192)
    val text = bounded.lowercase()
    if (mitigation.equals("challenge", true) || listOf("cf-chl-", "challenge-platform", "verify you are human")
            .any(text::contains)) return AniWaveResponseHint.VERIFICATION
    if (status == 429) return AniWaveResponseHint.RATE_LIMITED
    val errors = runCatching { ObjectMapper().readTree(bounded)?.get("errors") }.getOrNull()
    if (errors?.isArray == true && !errors.isEmpty) {
        if (errors.any { it.path("message").asText().lowercase().contains("temporarily disabled") }) {
            return AniWaveResponseHint.SERVICE_DISABLED
        }
        return AniWaveResponseHint.GRAPHQL_ERROR
    }
    return if ("<html" in text || "<!doctype html" in text) AniWaveResponseHint.HTML_ERROR else null
}

// Diagnostics retain fixed labels, parsed hosts, HTTP codes and normalized timing only.
// Never retain bodies, raw cookie/header values, delivery URLs or exception causes.
@ConsistentCopyVisibility
internal data class AniWaveFailure private constructor(
    val stage: AniWaveStage, val host: String, val problem: AniWaveProblem, val status: Int?,
    val hint: AniWaveResponseHint?, val retrySeconds: Long?, val deferred: Boolean,
) {
    fun retryIn(seconds: Long): AniWaveFailure = copy(retrySeconds = seconds.coerceAtLeast(0), deferred = true)
    fun forMetadata(): AniWaveFailure = copy(stage = AniWaveStage.METADATA)
    fun missingCatalog(): AniWaveFailure = copy(problem = AniWaveProblem.CATALOG_MISSING)
    val message: String get() = "AniWave ${stage.label}: ${problem.label} ($host" +
        status?.let { "; HTTP $it" }.orEmpty() + hint?.let { "; ${it.label}" }.orEmpty() +
        retrySeconds?.let { "; retry after ${it}s" }.orEmpty() + (if (deferred) "; cooldown active" else "") + ")."

    companion object {
        fun at(stage: AniWaveStage, url: String, problem: AniWaveProblem, status: Int? = null,
               hint: AniWaveResponseHint? = null, retrySeconds: Long? = null) =
            AniWaveFailure(stage, url.toHttpUrlOrNull()?.host ?: "unknown host", problem,
                status?.takeIf { it in 100..599 }, hint, retrySeconds?.takeIf { it >= 0 }, false)
    }
}

internal class AniWaveRequestException(
    val failure: AniWaveFailure,
    val previousFailures: List<AniWaveFailure> = emptyList(),
) : IOException((previousFailures + failure).distinct().take(3).joinToString(" ") { it.message }) {
    val failures: List<AniWaveFailure> get() = (previousFailures + failure).distinct().take(3)
}

internal fun Response.requireAniWaveSuccess(stage: AniWaveStage) {
    if (!isSuccessful) {
        val preview = runCatching { peekBody(8192).string() }.getOrDefault("")
        throw AniWaveRequestException(AniWaveFailure.at(stage, request.url.toString(), AniWaveProblem.HTTP, code,
            aniWaveResponseHint(code, header("cf-mitigated"), preview),
            aniWaveRetrySeconds(header("Retry-After"), header("X-RateLimit-Reset"), System.currentTimeMillis())))
    }
}

internal suspend fun <T> aniWaveFetch(stage: AniWaveStage, url: String, block: suspend () -> T): T = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: AniWaveRequestException) {
    throw error
} catch (error: IOException) {
    val problem = when (error) {
        is UnknownHostException -> AniWaveProblem.DNS
        is SSLException -> AniWaveProblem.TLS
        is InterruptedIOException -> AniWaveProblem.TIMEOUT
        else -> AniWaveProblem.CONNECTION
    }
    throw AniWaveRequestException(AniWaveFailure.at(stage, url, problem))
}

internal fun aniWaveFailureMessage(failures: List<AniWaveFailure>, fallback: String): String =
    failures.distinct().take(3).takeIf { it.isNotEmpty() }?.joinToString(" ") { it.message } ?: fallback
