package com.spool.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnitTests {
    @Test fun cleansOfficialVideoNoise() {
        assertEquals("Song", TitleClean.clean("Song (Official Video)"))
    }

    @Test fun removesLeadingTrackNumber() {
        assertEquals("Title", TitleClean.clean("01 - Title"))
    }

    @Test fun keepsPlainTitles() {
        assertEquals("Goodnight Moon", TitleClean.clean("Goodnight Moon"))
    }

    @Test fun sortsChaptersNaturally() {
        assertTrue(TitleClean.naturalCompare("Chapter 2", "Chapter 10") < 0)
        assertTrue(TitleClean.naturalCompare("Chapter 10", "Chapter 2") > 0)
    }

    @Test fun friendlyNetworkError() {
        assertTrue(Friendly.of(java.net.UnknownHostException("x")).startsWith("Can't reach"))
    }

    @Test fun friendlyRateLimit() {
        assertTrue(Friendly.of(RuntimeException("Yoto error 429: slow down")).contains("Too many requests"))
    }

    @Test fun friendlyLoginExpired() {
        assertTrue(Friendly.of(RuntimeException("Yoto error 401: nope")).contains("log in again"))
    }

    @Test fun friendlyFallbackKeepsFirstLine() {
        assertEquals("Something odd", Friendly.of(RuntimeException("Something odd\nsecond line")))
    }

    @Test fun friendlyYouTubeChanged() {
        assertTrue(Friendly.of(RuntimeException("ERROR: [youtube] abc: Unable to extract nsig function")).contains("downloader needs an update"))
    }

    @Test fun friendlyYoutube403IsNotYotoLogin() {
        assertTrue(Friendly.of(RuntimeException("unable to download video data: HTTP Error 403: Forbidden youtube")).contains("YouTube changed"))
    }
}
