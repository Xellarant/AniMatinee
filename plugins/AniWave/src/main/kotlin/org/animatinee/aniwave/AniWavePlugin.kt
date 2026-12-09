// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AniWavePlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(AniWaveProvider())
    }
}
