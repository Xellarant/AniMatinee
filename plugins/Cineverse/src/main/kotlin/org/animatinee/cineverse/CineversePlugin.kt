// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.cineverse

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class CineversePlugin : Plugin() {
    override fun load(context: Context) {
        CineverseBrand.entries.forEach { brand ->
            registerMainAPI(CineverseProvider(brand, CineverseClient(brand)))
        }
    }
}
