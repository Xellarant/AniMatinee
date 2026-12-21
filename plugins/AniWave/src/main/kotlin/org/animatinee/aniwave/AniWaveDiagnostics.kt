// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response

internal enum class AniWaveStage(val label: String) {
    CATALOG("catalog"), WATCH("watch page"), PLAYER("player API"), FRAME("player frame"),
    MANIFEST("HLS playlist"), MEDIA("video segment"), SUBTITLE("subtitle"),
}

internal enum class AniWaveProblem(val label: String) {
    HTTP("request rejected"), CONNECTION("connection failed"),
    DNS("hostname lookup failed"), TLS("TLS connection failed"), TIMEOUT("request timed out"),
    INVALID("invalid response"), MISMATCH("episode or audio mismatch"),
    UNAVAILABLE("episode or audio unavailable"), NO_SOURCES("no supported sources"),
}

// Only fixed labels, a parsed hostname and an HTTP code reach diagnostics. Never retain
// response bodies, cookie/header values, delivery URLs or an unsanitized exception cause.
@ConsistentCopyVisibility
internal data class AniWaveFailure private constructor(
    val stage: AniWaveStage, val host: String, val problem: AniWaveProblem, val status: Int?,
) {
    val message: String get() = "AniWave ${stage.label}: ${problem.label} ($host${status?.let { "; HTTP $it" }.orEmpty()})."

    companion object {
        fun at(stage: AniWaveStage, url: String, problem: AniWaveProblem, status: Int? = null) =
            AniWaveFailure(stage, url.toHttpUrlOrNull()?.host ?: "unknown host", problem, status?.takeIf { it in 100..599 })
    }
}

internal class AniWaveRequestException(val failure: AniWaveFailure) : IOException(failure.message)

internal fun Response.requireAniWaveSuccess(stage: AniWaveStage) {
    if (!isSuccessful) throw AniWaveRequestException(AniWaveFailure.at(stage, request.url.toString(), AniWaveProblem.HTTP, code))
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
