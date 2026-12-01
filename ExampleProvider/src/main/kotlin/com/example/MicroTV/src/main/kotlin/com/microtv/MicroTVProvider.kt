package com.microtv

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MicroTVPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MicroTVProvider())
    }
}
