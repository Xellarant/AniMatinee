// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.io.IOException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response

internal suspend fun <T> Call.readGuestBody(read: (Response) -> T): T = suspendCancellableCoroutine { waiting ->
    waiting.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = waiting.resumeWith(Result.failure(e))

        override fun onResponse(call: Call, response: Response) {
            val result = runCatching {
                response.use {
                    if (!waiting.isActive) return
                    read(it)
                }
            }
            waiting.resumeWith(result)
        }
    })
}
