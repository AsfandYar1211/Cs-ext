package com.historicalpoint

import com.lagradost.cloudstream3.extractors.Vidmoly

/**
 * CloudStream's built-in Vidmoly extractor only knows vidmoly.net / .me / .to / .biz.
 * These sites embed https://vidmoly.org/embed-xxxx.html, which no extractor matched,
 * so those links were silently dropped.
 */
class VidmolyOrg : Vidmoly() {
    override val mainUrl = "https://vidmoly.org"
}

class VidmolyCom : Vidmoly() {
    override val mainUrl = "https://vidmoly.com"
}

class VidmolyTv : Vidmoly() {
    override val mainUrl = "https://vidmoly.tv"
}
