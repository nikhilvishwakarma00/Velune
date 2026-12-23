// SPDX-License-Identifier: GPL-3.0
package com.nikhil.yt.innertube.models.response

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackExpiryTest {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private fun decode(extra: String) = json.decodeFromString<PlayerResponse>(
        """{
            "responseContext": {},
            "playabilityStatus": {"status": "OK"},
            "streamingData": {
                "adaptiveFormats": [{
                    "itag": 140, "mimeType": "audio/mp4", "bitrate": 128000,
                    "quality": "tiny", "url": "https://example.invalid/track"
                }]$extra
            }
        }"""
    ).streamingData!!

    @Test fun omittedLifetimeRetainsFormat() {
        val data = decode("")
        assertEquals(140, data.adaptiveFormats.single().itag)
        assertNull(data.expiresInSeconds)
    }

    @Test fun nullLifetimeIsUnknown() {
        assertNull(decode(""","expiresInSeconds":null""").expiresInSeconds)
    }

    @Test fun explicitLifetimeSurvives() {
        assertEquals(300, decode(""","expiresInSeconds":"300" """).expiresInSeconds)
        assertEquals(0, decode(""","expiresInSeconds":0""").expiresInSeconds)
    }
}
