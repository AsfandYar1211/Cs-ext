package com.qudratplay

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class QudratPlayPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(QudratPlayProvider())
        registerExtractorAPI(VidmolyOrg())
        registerExtractorAPI(VidmolyCom())
        registerExtractorAPI(VidmolyTv())
    }
}
