package com.voleybolveveleybol.volleystat.ui

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.ui.screens.Clip
import com.voleybolveveleybol.volleystat.ui.screens.ClipControl
import com.voleybolveveleybol.volleystat.ui.screens.PLAYBACK_BUFFER_MS
import com.voleybolveveleybol.volleystat.ui.screens.playbackPlayer
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The real player on a real file, with a stand-in for the decoder: which pictures of the video a clip shows, and what it asks the
 * server for. Whether a phone's decoder shows those pictures is tried on a device.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackBytesTest {
    /** Takes every picture when its time has come, as a decoder with a screen does, and keeps the times. */
    private class Pictures : BaseRenderer(C.TRACK_TYPE_VIDEO) {
        /** The times of the pictures since the last start or jump, in ms from the start of the video. */
        val shownMs = CopyOnWriteArrayList<Long>()
        private val input = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        private var streamStartUs = 0L
        private var lastUs = Long.MIN_VALUE
        private var ended = false

        override fun getName() = "pictures"
        override fun supportsFormat(format: Format) =
            RendererCapabilities.create(if (MimeTypes.isVideo(format.sampleMimeType)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)

        override fun onStreamChanged(formats: Array<out Format>, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId) {
            streamStartUs = offsetUs
        }

        override fun onPositionReset(positionUs: Long, joining: Boolean) {
            lastUs = Long.MIN_VALUE
            ended = false
            shownMs.clear()
        }

        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            while (!ended && lastUs <= positionUs) {
                input.clear()
                when (readSource(formatHolder, input, 0)) {
                    C.RESULT_BUFFER_READ -> if (input.isEndOfStream) ended = true else {
                        lastUs = input.timeUs
                        shownMs += (input.timeUs - streamStartUs) / 1000
                    }
                    C.RESULT_NOTHING_READ -> return
                }
            }
        }

        override fun isReady() = ended || lastUs != Long.MIN_VALUE || isSourceReady
        override fun isEnded() = ended
    }

    @get:Rule val folder = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val video = TinyVideo.bytes(seconds = 60, frameBytes = 12_500)
    private val server = MockWebServer()
    /** The first byte of every request, in the order the server saw them. */
    private val asked = CopyOnWriteArrayList<Long>()
    private val pictures = Pictures()
    private var player: ExoPlayer? = null

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            /** The bytes from the one the request names, as the server's /content does. */
            override fun dispatch(request: RecordedRequest): MockResponse {
                val from = request.getHeader("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
                asked += from.toLong()
                return MockResponse().setResponseCode(if (from == 0) 200 else 206).setHeader("Content-Type", "video/mp4").setHeader("Accept-Ranges", "bytes")
                    .setHeader("Content-Range", "bytes $from-${video.size - 1}/${video.size}").setBody(Buffer().write(video, from, video.size - from))
            }
        }
        server.start()
    }

    @After fun stop() {
        player?.release()
        shadowOf(Looper.getMainLooper()).idle()
        server.shutdown()
    }

    private fun newPlayer() =
        playbackPlayer(context, emptyMap(), RenderersFactory { _, _, _, _, _ -> arrayOf<Renderer>(pictures) }).also { player = it }

    /** Lets the phone's clock run, in the steps of a player, until [done]. The network has a clock of its own, so every step also waits a little. */
    private fun runUntil(what: String, limitMs: Long = 60_000, done: () -> Boolean) {
        var passed = 0L
        while (!done()) {
            assertTrue("$what: ${player!!.playbackState} at ${player!!.currentPosition} ms, ${player!!.playerError}", passed < limitMs)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(1)
            passed += 10
        }
    }

    /** Plays the clip from [address] until it has started again [rounds] times. Gives the pictures of its first round and the requests up to each start. */
    private fun play(address: String, startMs: Long, endMs: Long, rounds: Int): Pair<List<Long>, List<Int>> {
        val control = ClipControl(newPlayer()) {}
        control.show(Clip("card-1", address, startMs, endMs))
        val requests = mutableListOf<Int>()
        var first = emptyList<Long>()
        repeat(rounds) { round ->
            runUntil("the end of round ${round + 1}") { player!!.currentPosition > endMs - startMs - 200 }
            // The last pictures of the clip are taken on the way to its end, and the jump back empties the list.
            var last = pictures.shownMs.toList()
            runUntil("the start of round ${round + 2}") {
                val now = pictures.shownMs.toList()
                if (now.size >= last.size) last = now
                player!!.currentPosition < 200
            }
            if (round == 0) first = last
            requests += asked.size
        }
        assertNull(control.failed)
        player!!.release()
        return first to requests
    }

    @Test fun thePhonesCopyShowsTheSamePicturesAsTheServersVideo() {
        // The clip starts and ends between two key frames, and between two pictures.
        val fromServer = play(server.url("/v1/videos/video-1/content").toString(), 41_330, 47_350, rounds = 1).first
        val file = folder.newFile("kayit-1.mp4").apply { writeBytes(video) }
        asked.clear()
        val fromPhone = play(Uri.fromFile(file).toString(), 41_330, 47_350, rounds = 1).first

        assertEquals(fromServer, fromPhone)
        assertEquals("the phone's copy asks the server for nothing", 0, asked.size)
        // The key frame at second 41 is read too, because the first picture of the clip builds on it. The last one stands before the end.
        assertEquals((41_000L..47_320L step 40).toList(), fromPhone)
    }

    @Test fun aClipThatRepeatsAsksTheServerOnlyInItsFirstRound() {
        // The longest clip the server names: 6 seconds before the end of the rally and 2 after it.
        val (_, requests) = play(server.url("/v1/videos/video-1/content").toString(), 41_330, 49_330, rounds = 4)
        assertEquals("requests up to the start of each round: $requests", 1, requests.toSet().size)
    }

    @Test fun aLongVideoIsLoadedOnlyAFewSecondsAhead() {
        newPlayer().apply {
            setMediaItem(MediaItem.fromUri(server.url("/v1/videos/video-1/content").toString()))
            prepare()
            seekTo(5_000)
            play()
        }
        var ahead = 0L
        runUntil("ten seconds of the video") {
            ahead = maxOf(ahead, player!!.totalBufferedDuration)
            player!!.currentPosition >= 15_000
        }
        // Media3 looks at the limit after every MiB, which is a little over 3 seconds of this video.
        assertTrue("$ahead ms ahead", ahead in PLAYBACK_BUFFER_MS / 2..PLAYBACK_BUFFER_MS + 3_500L)
    }
}
