package com.voleybolveveleybol.volleystat.model

/** Where a player reads the video of a match from: this phone's own copy, or the server with the session in [headers]. */
data class PlaybackSource(val url: String, val headers: Map<String, String> = emptyMap(), val onPhone: Boolean = false)

/**
 * The one place that chooses the address for the clip of a question and for the range editor. [phoneCopy] is the address of the
 * file on this phone that the app has proven to be the server's video (PhoneCopy), or null. The session belongs to the server:
 * an address on the phone gets no header.
 */
fun playbackSource(phoneCopy: String?, serverUrl: String, headers: Map<String, String>): PlaybackSource =
    if (phoneCopy != null) PlaybackSource(phoneCopy, onPhone = true) else PlaybackSource(serverUrl, headers)

/**
 * What a player that already plays [playing] goes on with, now that [chosen] is the choice. The proof of a large file can come in
 * the middle of a clip. The clip then stays with the server to its end, because a new source starts it afresh. Every other change
 * counts at once: the copy on the phone failed, or another session or server took over.
 */
fun keepPlaying(playing: PlaybackSource?, chosen: PlaybackSource): PlaybackSource =
    if (playing != null && !playing.onPhone && chosen.onPhone) playing else chosen
