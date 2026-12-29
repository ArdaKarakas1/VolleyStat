package com.voleybolveveleybol.volleystat.ui

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.ui.screens.Clip
import com.voleybolveveleybol.volleystat.ui.screens.ClipControl
import com.voleybolveveleybol.volleystat.ui.screens.ClipView
import com.voleybolveveleybol.volleystat.ui.theme.VolleyStatTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A player that plays nothing: the test says what state it is in, and it keeps what it was asked for. */
@OptIn(UnstableApi::class)
private class HandSetPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
    var playback = Player.STATE_IDLE
    var plays = false
    var error: PlaybackException? = null
    /** Every clip the player was given, as "address start-end". */
    val started = mutableListOf<String>()
    val seeks = mutableListOf<Long>()

    fun show() = invalidateState()

    override fun getState(): State = State.Builder()
        .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
        .setPlaylist(listOf(MediaItemData.Builder("clip").setDurationUs(8_000_000).setIsSeekable(true).build()))
        .setPlaybackState(playback).setPlayerError(error)
        .setPlayWhenReady(plays, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        .build()

    override fun handleSetMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        val item = mediaItems.single()
        started += "${item.localConfiguration!!.uri} ${item.clippingConfiguration.startPositionMs}-${item.clippingConfiguration.endPositionMs}"
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        seeks += positionMs
        playback = Player.STATE_BUFFERING
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        plays = playWhenReady
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        error = null
        playback = Player.STATE_BUFFERING
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()
    override fun handleSetVideoOutput(videoOutput: Any): ListenableFuture<*> = Futures.immediateVoidFuture()
    override fun handleClearVideoOutput(videoOutput: Any?): ListenableFuture<*> = Futures.immediateVoidFuture()
}

/** What the clip player asks of a player, with a player whose state the test sets by hand (as in PlayerControlTest). */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipControlTest {
    private val player = HandSetPlayer()
    private var told = 0
    private val control = ClipControl(player) { told++ }

    private val winner = Clip("winner-1", "http://server/video", 1_000, 9_000)
    private val scorer = winner.copy(question = "scorer-1")
    private val nextRally = Clip("winner-2", "http://server/video", 20_000, 28_000)

    private fun playerIs(state: Int) {
        player.playback = state
        player.show()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun fail() {
        player.error = PlaybackException("connection lost", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        playerIs(Player.STATE_IDLE)
    }

    @Test fun theNextQuestionAboutTheSameRallyLetsTheClipGoOn() {
        control.show(winner)
        playerIs(Player.STATE_READY)
        control.show(scorer)
        assertEquals(listOf("http://server/video 1000-9000"), player.started)
        control.show(nextRally)
        assertEquals("http://server/video 20000-28000", player.started.last())
        assertTrue(player.plays)
    }

    @Test fun aClipThatEndedStartsAgainWithoutBeingOpenedAgain() {
        control.show(winner)
        repeat(3) {
            playerIs(Player.STATE_READY)
            playerIs(Player.STATE_ENDED)
        }
        assertEquals(listOf(0L, 0L, 0L), player.seeks)
        assertEquals(1, player.started.size)
    }

    @Test fun aFailureBelongsToItsQuestionAndTheNextOneTriesAgain() {
        control.show(winner)
        fail()
        assertEquals(winner, control.failed)
        assertEquals(1, told)

        // Another question about the same rally, with the same clip: it does not start with the failure of the first one.
        control.show(scorer)
        assertNull(control.failed)
        assertEquals(2, player.started.size)
        playerIs(Player.STATE_READY)
        assertNull(control.failed)
    }

    @Test fun aFailedClipComesBackOnRequestAndNotByItself() {
        control.show(winner)
        fail()
        control.show(winner.copy())
        // The screen draws again while the failure stands. The same question asks only through its button.
        assertEquals("a new drawing of the same question starts nothing", 1, player.started.size)

        control.retry()
        assertNull(control.failed)
        assertEquals(2, player.started.size)
        fail()
        assertEquals("a second failure is said again", winner, control.failed)
        assertEquals(2, told)
    }
}

/** What the screen shows of a clip that could not be played. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipViewTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aFailedClipHasAButtonThatTriesAgain() {
        val player = HandSetPlayer()
        val control = ClipControl(player) {}
        val clip = Clip("winner-1", "http://server/video", 1_000, 9_000)
        control.show(clip)
        compose.setContent { VolleyStatTheme { ClipView(control, clip) } }
        val context = ApplicationProvider.getApplicationContext<Context>()
        compose.onNodeWithText(context.getString(R.string.review_clip_failed)).assertDoesNotExist()

        compose.runOnIdle {
            player.error = PlaybackException("connection lost", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
            player.playback = Player.STATE_IDLE
            player.show()
        }
        compose.onNodeWithText(context.getString(R.string.review_clip_failed)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_retry)).performClick()
        compose.onNodeWithText(context.getString(R.string.review_clip_failed)).assertDoesNotExist()
        assertEquals(2, player.started.size)
    }

    /** The next question reaches the screen a moment before its clip reaches the player. */
    @Test fun theFailureOfAClipIsNotShownForTheNextQuestion() {
        val player = HandSetPlayer()
        val control = ClipControl(player) {}
        val clip = Clip("winner-1", "http://server/video", 1_000, 9_000)
        var asked by mutableStateOf(clip)
        control.show(clip)
        compose.setContent { VolleyStatTheme { ClipView(control, asked) } }
        val failed = ApplicationProvider.getApplicationContext<Context>().getString(R.string.review_clip_failed)
        compose.runOnIdle {
            player.error = PlaybackException("connection lost", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
            player.playback = Player.STATE_IDLE
            player.show()
        }
        compose.onNodeWithText(failed).assertIsDisplayed()
        asked = clip.copy(question = "winner-2", startMs = 20_000, endMs = 28_000)
        compose.waitForIdle()
        compose.onNodeWithText(failed).assertDoesNotExist()
    }
}
