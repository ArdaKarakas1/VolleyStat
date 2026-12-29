package com.voleybolveveleybol.volleystat.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which address a player of the match video gets, and when a clip that plays may change it. */
class PlaybackSourceTest {
    private val session = mapOf("Authorization" to "Bearer session-token-1")
    private val server = PlaybackSource("http://server/v1/videos/video-1/content", session)
    private val phone = PlaybackSource("file:///data/recordings/kayit-1.mp4", onPhone = true)

    @Test fun theSessionGoesToTheServerAndToNoAddressOnThePhone() {
        assertEquals(server, playbackSource(null, server.url, session))
        val onPhone = playbackSource(phone.url, server.url, session)
        assertEquals(phone, onPhone)
        assertTrue("an address on the phone gets no header", onPhone.headers.isEmpty())
    }

    @Test fun aClipFromTheServerPlaysToItsEndAndAFailedCopyMakesWayAtOnce() {
        assertEquals("the first choice counts", phone, keepPlaying(null, phone))
        assertEquals("a proof in the middle of a clip does not start it afresh", server, keepPlaying(server, phone))
        assertEquals("the copy failed", server, keepPlaying(phone, server))
        val next = server.copy(headers = mapOf("Authorization" to "Bearer session-token-2"))
        assertEquals("another session took over", next, keepPlaying(server, next))
    }
}
