package com.historicalpoint

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class HistoricalPointPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(HistoricalPointProvider())
        registerExtractorAPI(VidmolyOrg())
        registerExtractorAPI(VidmolyCom())
        registerExtractorAPI(VidmolyTv())
    }
}
