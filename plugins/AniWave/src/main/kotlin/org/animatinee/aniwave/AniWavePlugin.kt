// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

@CloudstreamPlugin
class AniWavePlugin : Plugin() {
    private val verificationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var provider: AniWaveProvider? = null
    override fun load(context: Context) {
        provider = AniWaveProvider(verificationScope = verificationScope).also { registerMainAPI(it) }
    }

    override fun beforeUnload() {
        provider?.close()
        verificationScope.cancel()
    }
}
