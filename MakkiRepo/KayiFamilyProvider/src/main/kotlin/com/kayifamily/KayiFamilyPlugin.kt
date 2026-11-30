package com.kayifamily

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class KayiFamilyPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(KayiFamilyProvider())
        registerExtractorAPI(VidmolyOrg())
        registerExtractorAPI(VidmolyCom())
        registerExtractorAPI(VidmolyTv())
    }
}
