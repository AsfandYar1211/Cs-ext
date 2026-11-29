package com.telegramstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class TelegramPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(TelegramProvider())
    }
}
