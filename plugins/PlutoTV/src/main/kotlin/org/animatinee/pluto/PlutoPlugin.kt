// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from PlutoTVPlugin.kt by Bnyro, Bnyro/GermanProviders at
// 2589f45f9cace1e01ac53d82a825a1a8d400b070.
package org.animatinee.pluto

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class PlutoPlugin : Plugin() {
    override fun load(context: Context) = registerMainAPI(PlutoProvider())
}
