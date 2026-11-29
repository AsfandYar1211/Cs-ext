package com.makkitv

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MakkiTvPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MakkiTvProvider())
        // Host used by makkitv episode pages (looks like a StreamWish clone).
        registerExtractorAPI(BestWish())
    }
}
