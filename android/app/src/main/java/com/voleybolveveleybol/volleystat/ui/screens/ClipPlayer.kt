package com.voleybolveveleybol.volleystat.ui.screens

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.voleybolveveleybol.volleystat.R
import kotlinx.coroutines.delay

/**
 * Where the players read the video from. [headers] go with every request, the session's
 * `Authorization: Bearer` among them; the address stays the video's own, so no token
 * ever stands in a URL. Other schemes than http(s) are read as before.
 */
@OptIn(UnstableApi::class)
internal fun playbackDataSource(context: Context, headers: Map<String, String>): DataSource.Factory =
    DefaultDataSource.Factory(context, DefaultHttpDataSource.Factory().setDefaultRequestProperties(headers))

/**
 * What a player loads ahead of the picture, and what it keeps behind it. The clip of a question is at most 8 seconds long
 * (CLIP_BEFORE_END_MS and CLIP_AFTER_END_MS in backend/app/jobs.py), so a whole clip stays in memory. Its next round, and a step
 * back in the range editor, then ask the server for nothing.
 */
internal const val PLAYBACK_BUFFER_MS = 10_000

/**
 * A silent player that reads through [playbackDataSource]. Media3 loads up to 50 seconds ahead on its own, which is several copies
 * of a clip that repeats, and it throws away what it has shown. A test puts [renderers] of its own here.
 */
@OptIn(UnstableApi::class)
internal fun playbackPlayer(
    context: Context, headers: Map<String, String>, renderers: RenderersFactory = DefaultRenderersFactory(context),
): ExoPlayer = ExoPlayer.Builder(context, renderers, DefaultMediaSourceFactory(playbackDataSource(context, headers)))
    .setLoadControl(
        DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                PLAYBACK_BUFFER_MS, PLAYBACK_BUFFER_MS,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS, DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            )
            // From the key frame on: without it the kept pictures could not be decoded again.
            .setBackBuffer(PLAYBACK_BUFFER_MS, true)
            .build()
    )
    .build().apply { volume = 0f }

/** The part of the video one question is about. [question] is the card: two cards of one rally show the same part. */
data class Clip(val question: String, val url: String, val startMs: Long, val endMs: Long) {
    fun samePartAs(other: Clip) = url == other.url && startMs == other.startMs && endMs == other.endMs
}

/** The clip player's hold on a player. It takes any player, so a test can put one in whose state it sets by hand. */
internal class ClipControl(val player: Player, private val onFailed: () -> Unit) {
    private var shown: Clip? = null

    /** The clip that could not be played. The failure belongs to the question it happened on and to no other. */
    var failed by mutableStateOf<Clip?>(null)
        private set

    init {
        player.playWhenReady = true
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                failed = shown
                onFailed()
            }

            // The clip starts again by going back, not with the player's own repeat mode: that one opens the video anew for every
            // round and loads the clip again.
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) player.seekTo(0)
            }
        })
    }

    /** Puts [clip] on. The next question about the same part lets a clip that runs go on, and starts one that failed again. */
    fun show(clip: Clip) {
        if (clip == shown) return
        val goesOn = failed == null && shown?.samePartAs(clip) == true
        shown = clip
        if (!goesOn) start(clip)
    }

    /** The person asks for the clip again after a failure. */
    fun retry() {
        shown?.let(::start)
    }

    /** The person asks for the clip from its start. */
    fun replay() {
        player.seekTo(0)
        player.play()
    }

    private fun start(clip: Clip) {
        failed = null
        player.setMediaItem(
            MediaItem.Builder().setUri(clip.url)
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(clip.startMs).setEndPositionMs(clip.endMs).build())
                .build()
        )
        player.prepare()
    }

    /** A released player drops its listeners itself. */
    fun release() = player.release()
}

/**
 * Plays one part of the match video in a loop, without sound. The video is the phone's own copy or the one on the server
 * (PlaybackSource). From the server the player asks for the byte ranges it needs, with [headers] on every request. A tap restarts
 * the clip. [onFailed] hears of every failure: the caller can then name another address, and until it does, the screen shows the
 * failure with a button that tries again.
 */
@Composable
fun ClipPlayer(clip: Clip, headers: Map<String, String>, onFailed: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val tell by rememberUpdatedState(onFailed)
    // A new session (another token) needs a new player: the headers are fixed when the player is built.
    val control = remember(headers) { ClipControl(playbackPlayer(context, headers)) { tell() } }
    DisposableEffect(control) { onDispose { control.release() } }
    LaunchedEffect(control, clip) { control.show(clip) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { control.player.pause() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { control.player.play() }
    ClipView(control, clip, modifier)
}

/** The picture of the clip, or what stands in its place when it could not be played. */
@Composable
internal fun ClipView(control: ClipControl, clip: Clip, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.review_clip_description)
    val replay = stringResource(R.string.review_replay)
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (control.failed == clip) {
            // A short loss of the connection ends playback for good unless somebody asks for the clip again.
            PlaybackFailed(stringResource(R.string.review_clip_failed), onRetry = control::retry)
        } else {
            AndroidView(
                factory = { PlayerView(it).apply { useController = false } },
                // Another session or another source brings another player, and the view stays the same.
                update = { it.player = control.player },
                modifier = Modifier.fillMaxSize().semantics { contentDescription = description }
                    .clickable(onClickLabel = replay, onClick = control::replay),
            )
        }
    }
}

/** What stands in place of a picture that could not be played, on the dark ground of a player. */
@Composable
internal fun PlaybackFailed(text: String, onRetry: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(16.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Color.White, textAlign = TextAlign.Center)
        TextButton(onClick = onRetry) { Text(stringResource(R.string.action_retry), color = Color.White) }
    }
}

/**
 * The range editor's hold on a player: the whole video, prepared once and then only moved through.
 * It takes any player, so a test can put one in whose state it sets by hand. [onFailed] hears of a
 * failure and of the place where the picture stood.
 */
internal class PlayerControl(val player: Player, private val onFailed: (atMs: Long) -> Unit = {}) : VideoControl {
    override var positionMs by mutableLongStateOf(0L)
        private set
    override var playing by mutableStateOf(false)
        private set
    override var ended by mutableStateOf(false)
        private set
    override var failed by mutableStateOf(false)
        private set
    override var ready by mutableStateOf(false)
        private set

    init {
        player.addListener(object : Player.Listener {
            // A player that failed stands idle and shows no picture.
            override fun onPlayerError(error: PlaybackException) {
                failed = true
                ready = false
                onFailed(player.currentPosition)
            }
        })
    }

    override fun positionNow(): Long = player.currentPosition.also { positionMs = it }

    // Seek parameters are a part of Media3 that may change between releases. The library version is pinned.
    @OptIn(UnstableApi::class)
    override fun seekTo(positionMs: Long, exact: Boolean) {
        // A key frame can be shown at once. The exact frame has to be decoded from the key frame before it.
        (player as? ExoPlayer)?.setSeekParameters(if (exact) SeekParameters.EXACT else SeekParameters.CLOSEST_SYNC)
        player.seekTo(positionMs)
        this.positionMs = positionMs
        ended = false
        // The picture of the new place is not there yet. The next look that finds it says so.
        ready = false
    }

    override fun play() {
        player.play()
        playing = true
    }

    override fun pause() {
        player.pause()
        playing = false
    }

    override fun speed(fast: Boolean) = player.setPlaybackSpeed(if (fast) 2f else 1f)

    /** A failed player stands idle. Preparing it again reads the video from where the picture stood. */
    override fun retry() {
        failed = false
        player.prepare()
    }

    /** Looks at the player. Where playback has to stop is the editor's rule, not the player's. */
    fun look() {
        positionMs = player.currentPosition
        ended = player.playbackState == Player.STATE_ENDED
        // A player that is ready has the frame of its position on its surface, and one that ended keeps its last frame.
        ready = player.playbackState == Player.STATE_READY || ended
    }

    /** A released player drops its listeners itself. */
    fun release() = player.release()
}

/** Where the editor's picture stood, and whether it moved, when its player failed. The player that takes over goes on from there. */
private class Stand(var atMs: Long, var playing: Boolean)

/**
 * The video of the range editor, without sound, playing from [startMs]. It is prepared once for
 * the whole file, so moving through it asks the server only for the bytes of the new position.
 * [url], [headers] and [onFailed] are what they are for [ClipPlayer]. With [playing] false it opens standing still, for a
 * screen whose first words have to be read before the match goes on.
 */
@Composable
fun rememberEditorVideo(url: String, startMs: Long, headers: Map<String, String>, onFailed: () -> Unit, playing: Boolean = true): EditorVideo {
    val context = LocalContext.current
    val tell by rememberUpdatedState(onFailed)
    val stand = remember { Stand(startMs, playing) }
    val control = remember(url, headers) {
        lateinit var own: PlayerControl
        own = PlayerControl(playbackPlayer(context, headers)) { atMs ->
            stand.atMs = atMs
            stand.playing = own.playing
            tell()
        }
        own.apply {
            player.setMediaItem(MediaItem.fromUri(url))
            player.prepare()
            seekTo(stand.atMs, exact = true)
            if (stand.playing) play()
        }
    }
    DisposableEffect(control) { onDispose { control.release() } }
    LaunchedEffect(control) {
        while (true) {
            control.look()
            delay(50)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { control.pause() }
    val description = stringResource(R.string.editor_video_description)
    return remember(control) {
        EditorVideo(control) {
            AndroidView(
                factory = { PlayerView(it).apply { useController = false } },
                // Another source brings another player, and the view stays the same.
                update = { it.player = control.player },
                modifier = Modifier.fillMaxSize().semantics { contentDescription = description },
            )
        }
    }
}
