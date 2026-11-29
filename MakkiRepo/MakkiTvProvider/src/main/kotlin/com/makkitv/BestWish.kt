package com.makkitv

import com.lagradost.cloudstream3.extractors.StreamWishExtractor

/**
 * makkitv episode pages link to https://bestwish.lol/<id>.
 * If that host runs the StreamWish player, the built-in extractor logic works as-is.
 * If it doesn't, this extractor simply returns nothing and is harmless.
 */
class BestWish : StreamWishExtractor() {
    override val name = "BestWish"
    override val mainUrl = "https://bestwish.lol"
}
