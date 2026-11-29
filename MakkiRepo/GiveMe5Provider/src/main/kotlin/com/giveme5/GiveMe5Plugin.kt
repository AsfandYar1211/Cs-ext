package com.giveme5

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class GiveMe5Plugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GiveMe5Provider())
        registerExtractorAPI(VidmolyOrg())
        registerExtractorAPI(VidmolyCom())
        registerExtractorAPI(VidmolyTv())
    }
}
