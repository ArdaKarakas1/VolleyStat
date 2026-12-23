package com.voleybolveveleybol.volleystat.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.Settings
import android.view.OrientationEventListener
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.Preview
import androidx.camera.core.ZoomState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.model.EarlyEnd
import com.voleybolveveleybol.volleystat.model.MAX_RECORDING_BYTES
import com.voleybolveveleybol.volleystat.model.RecordingMeter
import com.voleybolveveleybol.volleystat.model.RecordingRoom
import com.voleybolveveleybol.volleystat.model.RoomLimit
import com.voleybolveveleybol.volleystat.model.roomAhead
import com.voleybolveveleybol.volleystat.model.roomLeft
import com.voleybolveveleybol.volleystat.ui.components.Notice
import com.voleybolveveleybol.volleystat.ui.components.PrimaryButton
import com.voleybolveveleybol.volleystat.ui.components.SecondaryButton
import com.voleybolveveleybol.volleystat.ui.components.Tone
import com.voleybolveveleybol.volleystat.ui.formatClock
import com.voleybolveveleybol.volleystat.ui.formatZoom
import com.voleybolveveleybol.volleystat.ui.theme.LocalVsColors
import kotlinx.coroutines.delay
import java.io.File
import java.util.WeakHashMap

/** What the recording screen shows. Everything here comes from the camera or the file system. */
data class RecordUi(
    val recording: Boolean = false,
    val paused: Boolean = false,
    val elapsedMs: Long = 0,
    /** How long the recorder can go on, or a new recording could. Null while nobody can say it: a recording has just begun. */
    val room: RecordingRoom? = null,
    val failed: Boolean = false,
    val cameraUnavailable: Boolean = false,
    /** The phone feels that it is held upright. Null while it can not tell: the shape of the display then speaks for it. */
    val heldUpright: Boolean? = null,
    /** The smallest zoom ratio the camera reports. Null until a camera is bound. */
    val smallestZoom: Float? = null,
    val wide: Boolean = false,
)

/** The space between the controls and the edge of the screen. */
private val EDGE = 16.dp
private val ROUND_CONTROL = 56.dp
private val RECORD_BUTTON = 80.dp

@Composable
private fun RoundControl(icon: Int, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(ROUND_CONTROL).background(Color.Black.copy(alpha = 0.55f), CircleShape)) {
        Icon(painterResource(icon), contentDescription = description, tint = Color.White, modifier = Modifier.size(28.dp))
    }
}

/** 1x and the wide lens. The chosen one is filled, so the picture and the button say the same. */
@Composable
private fun LensSwitch(wideRatio: Float, wide: Boolean, onWide: (Boolean) -> Unit, vertical: Boolean) {
    val choices: @Composable () -> Unit = {
        listOf(true, false).forEach { choice ->
            val ratio = formatZoom(if (choice) wideRatio else 1f)
            val label = if (choice) stringResource(R.string.record_zoom_wide, ratio) else stringResource(R.string.record_zoom_normal)
            val chosen = choice == wide
            Box(
                Modifier.size(48.dp).clip(CircleShape).background(if (chosen) Color.White else Color.Black.copy(alpha = 0.55f))
                    .border(1.dp, Color.White, CircleShape).selectable(selected = chosen, role = Role.RadioButton, onClick = { onWide(choice) }).semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                // The circle does not grow with the text size of the phone, so the text in it does not either.
                val size = with(LocalDensity.current) { 14.dp.toSp() }
                Text(ratio, fontSize = size, style = MaterialTheme.typography.labelLarge, color = if (chosen) Color.Black else Color.White, modifier = Modifier.clearAndSetSemantics {})
            }
        }
    }
    if (vertical) Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) { choices() } else Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { choices() }
}

/** Where the brackets stand, for the tests. They have no meaning for a screen reader. */
internal const val FRAMING_TAG = "framing"
private val FRAMING_ARM = 28.dp
/** From the brackets to the controls and to the edge of the picture. */
private val FRAMING_GAP = 12.dp

/** Corner brackets that only help the user line the court up. Nothing here claims a detected court. */
@Composable
private fun FramingGuides(modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier) {
        // Arms that touch or cross draw another figure than a frame, so a small area gets none.
        val room = FRAMING_ARM * 2 + 16.dp
        if (maxWidth < room || maxHeight < room) return@BoxWithConstraints
        Canvas(Modifier.fillMaxSize().testTag(FRAMING_TAG)) {
            val arm = FRAMING_ARM.toPx()
            val stroke = 3.dp.toPx()
            val tint = Color.White.copy(alpha = 0.85f)
            listOf(Offset(0f, 0f) to Offset(1f, 1f), Offset(size.width, 0f) to Offset(-1f, 1f), Offset(0f, size.height) to Offset(1f, -1f), Offset(size.width, size.height) to Offset(-1f, -1f))
                .forEach { (corner, direction) ->
                    drawLine(tint, corner, corner.copy(x = corner.x + arm * direction.x), stroke)
                    drawLine(tint, corner, corner.copy(y = corner.y + arm * direction.y), stroke)
                }
        }
    }
}

@Composable
private fun TimerChip(ui: RecordUi) {
    val colors = LocalVsColors.current
    Row(
        Modifier.background(if (ui.paused) Color.Black.copy(alpha = 0.6f) else colors.recording, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(10.dp).background(Color.White, CircleShape))
        Text(
            if (ui.paused) stringResource(R.string.record_paused) + "  " + formatClock(ui.elapsedMs) else formatClock(ui.elapsedMs),
            style = MaterialTheme.typography.titleSmall, color = Color.White,
        )
    }
}

/** Before a recording only the space on the phone is worth a warning. The person can do something about it then. */
private fun RecordingRoom.warns(recording: Boolean): Boolean = short && (recording || limit == RoomLimit.SPACE)

/**
 * One text over the picture. [minutes] stands in it when it names some. A screen reader gets [spoken] by itself: a text with minutes in it
 * changes all the time near the end of a recording, and nobody can listen to a number every minute.
 */
internal data class CameraWord(val text: Int, val minutes: Int? = null, val spoken: Int = text)

/** What the camera screen says at one moment, at most two things at a time: the court lies under them, and the captain has to see it. */
internal data class CameraWords(
    val warning: CameraWord? = null,
    /** A plain line. Before a recording it is the length of the recording, because the captain can still plan the match with it. */
    val line: CameraWord? = null,
    /** The app found no wide lens. This stands until the person closes it. */
    val noWide: Boolean = false,
)

private fun roomWord(room: RecordingRoom, recording: Boolean, paused: Boolean): CameraWord {
    val space = room.limit == RoomLimit.SPACE
    val gone = room.minutes < 1
    val text = when {
        !recording && !space -> R.string.record_room_size
        !recording && gone -> R.string.record_room_none
        !recording -> if (room.short) R.string.record_room_short else R.string.record_room_space
        // Nothing is written in a pause, so no end comes closer before the person goes on.
        paused -> if (gone) R.string.record_paused_ending else R.string.record_paused_left
        gone -> if (space) R.string.record_ending_space else R.string.record_ending_size
        !room.short -> R.string.record_left
        else -> if (space) R.string.record_left_space else R.string.record_left_size
    }
    return CameraWord(text, room.roundMinutes, spoken = if (gone) text else R.string.record_little_left)
}

/**
 * True when two boxes do not fit over the far half of the picture with the usual text size. [width] is what the system bars and a cutout
 * leave of the screen, [height] is all of it. On a tall display half of the height is room enough.
 */
internal fun lowScreen(width: Dp, height: Dp): Boolean = height < 360.dp || (height < width && width < 640.dp)

/**
 * [upright]: the phone stands on its short edge, as far as anybody knows. [noWideClosed]: the person has read that there is no wide lens.
 * [low]: before a recording the screen has room for one box, see [lowScreen]. Only an error keeps the space on the phone below it: the space
 * can be its reason, and the two scroll.
 */
internal fun cameraWords(ui: RecordUi, upright: Boolean, noWideClosed: Boolean, low: Boolean = false): CameraWords {
    if (ui.cameraUnavailable) return CameraWords(CameraWord(R.string.record_no_camera))
    val room = ui.room?.let { roomWord(it, ui.recording, ui.paused) }
    // What stops the picture itself comes before the space on the phone.
    val warning = when {
        ui.failed -> CameraWord(R.string.record_error)
        // The guide asks for a landscape picture; the hint appears only while it can still be followed.
        !ui.recording && upright -> CameraWord(R.string.record_rotate)
        else -> room.takeIf { ui.room?.warns(ui.recording) == true }
    }
    val noWide = !ui.recording && (warning == null || (warning == room && !low)) && !noWideClosed && ui.smallestZoom != null && wideRatio(ui.smallestZoom) == null
    return CameraWords(
        warning,
        when {
            // The person can close the card and turn the phone, so the minutes only wait here.
            low && (noWide || warning?.text == R.string.record_rotate) -> null
            warning == null || warning != room -> room ?: CameraWord(R.string.record_keep_open).takeIf { ui.recording }
            else -> null
        },
        noWide,
    )
}

@Composable
private fun CameraWord.words(): String = if (minutes == null) stringResource(text) else stringResource(text, minutes)

@Composable
private fun RecordMessages(words: CameraWords, onCloseNoWide: () -> Unit, modifier: Modifier = Modifier) {
    val box = Modifier.background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
    Column(modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        words.warning?.let { warning ->
            Box {
                Notice(warning.words(), if (warning.text == R.string.record_no_camera) Tone.NEGATIVE else Tone.CAUTION)
                // The words for a screen reader stand in a node of their own. Compose reports a live region again whenever its size
                // changes, and the notice grows and shrinks with its number.
                val spoken = stringResource(warning.spoken)
                Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = spoken })
            }
        }
        words.line?.let { Text(it.words(), style = MaterialTheme.typography.bodyMedium, color = Color.White, textAlign = TextAlign.Center, modifier = box.padding(horizontal = 12.dp, vertical = 8.dp)) }
        if (words.noWide) {
            Row(box, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.record_no_wide), style = MaterialTheme.typography.bodySmall, color = Color.White, modifier = Modifier.weight(1f, fill = false).padding(start = 12.dp, top = 8.dp, bottom = 8.dp))
                IconButton(onClick = onCloseNoWide) { Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.record_no_wide_close), tint = Color.White) }
            }
        }
    }
}

/** Record: a red disc. Stop: a red square inside a white ring. */
@Composable
private fun RecordButton(ui: RecordUi, onStart: () -> Unit, onStop: () -> Unit) {
    val colors = LocalVsColors.current
    val label = stringResource(if (ui.recording) R.string.record_stop else R.string.record_start)
    IconButton(
        onClick = if (ui.recording) onStop else onStart, enabled = !ui.cameraUnavailable,
        modifier = Modifier.size(RECORD_BUTTON).border(4.dp, Color.White, CircleShape).semantics { role = Role.Button },
    ) {
        if (ui.recording) {
            Icon(painterResource(R.drawable.ic_stop), contentDescription = label, tint = colors.recording, modifier = Modifier.size(40.dp))
        } else {
            Box(Modifier.size(60.dp).background(colors.recording, CircleShape)) { Icon(painterResource(R.drawable.ic_videocam), contentDescription = label, tint = Color.White, modifier = Modifier.align(Alignment.Center).size(28.dp)) }
        }
    }
}

/**
 * 06: the controls over the camera picture. A match is filmed with the phone on its side, so
 * the landscape layout puts the controls under the right thumb like a camera app; the portrait
 * layout stays usable and asks the user to turn the phone.
 */
@Composable
fun RecordOverlay(
    ui: RecordUi,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onPauseResume: () -> Unit,
    onSwitchCamera: () -> Unit,
    onBack: () -> Unit,
    onWide: (Boolean) -> Unit = {},
    /** The shape of the picture follows the display. In a split screen the window can have the other one. */
    pictureWide: Boolean = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE,
    preview: @Composable () -> Unit,
) {
    val portrait = LocalConfiguration.current.orientation != Configuration.ORIENTATION_LANDSCAPE
    val back: @Composable () -> Unit = { RoundControl(R.drawable.ic_arrow_back, stringResource(R.string.action_back), onBack) }
    val pause: @Composable () -> Unit = {
        if (ui.recording) {
            RoundControl(if (ui.paused) R.drawable.ic_play_arrow else R.drawable.ic_pause, stringResource(if (ui.paused) R.string.record_resume else R.string.record_pause), onPauseResume)
        } else {
            // The lens is a choice for the framing. A recording keeps the one it started with.
            val wideRatio = ui.smallestZoom?.let(::wideRatio)
            if (wideRatio != null) LensSwitch(wideRatio, ui.wide, onWide, vertical = !portrait) else Spacer(Modifier.size(ROUND_CONTROL))
        }
    }
    val switch: @Composable () -> Unit = {
        if (ui.recording) {
            Spacer(Modifier.size(ROUND_CONTROL))
        } else {
            RoundControl(R.drawable.ic_cameraswitch, stringResource(R.string.record_switch), onSwitchCamera, enabled = !ui.cameraUnavailable)
        }
    }
    // The display can lie on its side while the phone stands upright, and the other way round where rotation is locked.
    val upright = ui.heldUpright ?: portrait
    var noWideClosed by rememberSaveable { mutableStateOf(false) }
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        // The box has the shape of the recording, so nothing outside the file's picture can show at its edges.
        val shape = if (pictureWide) 16f / 9f else 9f / 16f
        val besidePicture = (maxWidth - minOf(maxWidth, maxHeight * shape)) / 2
        val abovePicture = (maxHeight - minOf(maxHeight, maxWidth / shape)) / 2
        Box(Modifier.align(Alignment.Center).aspectRatio(shape).clipToBounds()) { preview() }
        val words = cameraWords(ui, upright, noWideClosed, lowScreen(maxWidth - insets.calculateLeftPadding(direction) - insets.calculateRightPadding(direction), maxHeight))
        // The near half of the court lies in the lower half of the picture. The messages stand beside the back button, and before a recording
        // they end above that half. Larger text gets more of the height, and a longer text scrolls.
        val half = maxHeight / 2 * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val messageHeight = if (ui.recording) maxHeight else half - insets.calculateTopPadding() - EDGE
        // The brackets stand in the part of the picture that no button covers. No message moves them: the captain fits the court into them,
        // so they have to mean the same place of the picture whatever the screen says. [right] and [bottom] are what the controls take
        // of the screen there.
        val stage: @Composable (Modifier, Dp, Dp) -> Unit = { modifier, right, bottom ->
            val pictureStart = (besidePicture - insets.calculateLeftPadding(direction) - EDGE).coerceAtLeast(0.dp)
            val pictureEnd = (besidePicture - insets.calculateRightPadding(direction) - right).coerceAtLeast(0.dp)
            Box(modifier) {
                if (!ui.recording) {
                    FramingGuides(
                        Modifier.fillMaxSize().padding(
                            start = pictureStart, top = (abovePicture - insets.calculateTopPadding() - EDGE).coerceAtLeast(ROUND_CONTROL),
                            end = pictureEnd, bottom = (abovePicture - insets.calculateBottomPadding() - bottom).coerceAtLeast(0.dp),
                        ).padding(FRAMING_GAP),
                    )
                }
                // On its side the display has room to leave the brackets free. On a tall one the words need the whole width.
                val bracket = if (portrait) 0.dp else FRAMING_GAP + FRAMING_ARM + 8.dp
                Row(Modifier.fillMaxWidth()) {
                    Box(Modifier.width(maxOf(ROUND_CONTROL + 8.dp, if (portrait) 0.dp else pictureStart + bracket))) { back() }
                    Column(Modifier.weight(1f).heightIn(max = messageHeight), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (ui.recording) TimerChip(ui)
                        RecordMessages(words, onCloseNoWide = { noWideClosed = true }, Modifier.fillMaxWidth())
                    }
                    Spacer(Modifier.width(if (portrait) 0.dp else pictureEnd + bracket))
                }
            }
        }
        // The buttons get their room first, and the picture's messages and brackets what is left.
        if (portrait) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(EDGE)) {
                stage(Modifier.weight(1f).fillMaxWidth(), EDGE, EDGE + RECORD_BUTTON + 12.dp)
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                    pause()
                    RecordButton(ui, onStart, onStop)
                    switch()
                }
            }
        } else {
            Row(Modifier.fillMaxSize().safeDrawingPadding().padding(EDGE), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                stage(Modifier.weight(1f).fillMaxHeight(), EDGE + RECORD_BUTTON + 16.dp, EDGE)
                Column(Modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceEvenly) {
                    switch()
                    RecordButton(ui, onStart, onStop)
                    pause()
                }
            }
        }
    }
}

/** Shown before the system dialog and after a refusal. A refusal is not an error: the gallery still works. */
@Composable
fun RecordPermissionScreen(denied: Boolean, onGrant: () -> Unit, onOpenSettings: () -> Unit, onUseGallery: () -> Unit, onBack: () -> Unit) {
    FlowScaffold(
        title = stringResource(R.string.source_camera_title), onBack = onBack,
        actions = {
            if (denied) {
                PrimaryButton(stringResource(R.string.record_open_settings), onOpenSettings)
            } else {
                PrimaryButton(stringResource(R.string.record_permission_action), onGrant, icon = R.drawable.ic_videocam)
            }
            SecondaryButton(stringResource(R.string.record_use_gallery), onUseGallery, icon = R.drawable.ic_photo_library)
        },
    ) {
        Text(stringResource(R.string.record_permission_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.record_permission_body), style = MaterialTheme.typography.bodyMedium)
        if (denied) Notice(stringResource(R.string.record_permission_denied), Tone.CAUTION)
    }
}

/** What an activity asked for [before] its first camera screen, and how many of them it holds. */
private class WideHold(val before: Int) { var screens = 0 }

/** Read and written on the main thread only. */
private val wideHolds = WeakHashMap<Activity, WideHold>()

/**
 * Keeps the display on its side while the camera is open. A match is filmed that way, and this request holds with automatic
 * rotation off too. The value of [before] is saved: an activity that Android rebuilds starts with this screen's own request, and
 * reading it there would leave the whole app on its side. One camera screen can still fade out while the next one is open, so the
 * activity gets its old request back when the last of them is gone.
 */
@Composable
internal fun WideWhileOpen() {
    val activity = LocalActivity.current ?: return
    val before = rememberSaveable { wideHolds[activity]?.before ?: activity.requestedOrientation }
    DisposableEffect(activity) {
        val hold = wideHolds.getOrPut(activity) { WideHold(before) }
        hold.screens++
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose {
            hold.screens--
            if (hold.screens == 0) {
                wideHolds.remove(activity)
                activity.requestedOrientation = hold.before
            }
        }
    }
}

/** Owns the camera. The permission is requested here, at the moment the user chose to record. No audio is recorded. */
@Composable
fun RecordRoute(
    prepareFile: () -> File,
    /** The recorder closed its file. Null when the person ended the recording. */
    onRecorded: (EarlyEnd?) -> Unit,
    onUseGallery: () -> Unit,
    onBack: () -> Unit,
    /** True while the screen has a camera or waits for one. The permission question and a phone without a camera film nothing. */
    onFilming: (Boolean) -> Unit = {},
    videoCapture: VideoCapture<Recorder> = remember { matchVideo() },
    maxBytes: Long = MAX_RECORDING_BYTES,
) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var refused by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        granted = allowed
        refused = !allowed
    }
    // The user may have allowed the camera in the phone's settings and come back.
    LifecycleResumeEffect(Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            granted = true
            refused = false
        }
        onPauseOrDispose {}
    }
    if (!granted) {
        RecordPermissionScreen(
            denied = refused,
            onGrant = { permission.launch(Manifest.permission.CAMERA) },
            onOpenSettings = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) },
            onUseGallery = onUseGallery, onBack = onBack,
        )
        return
    }

    WideWhileOpen()
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    var backCamera by rememberSaveable { mutableStateOf(true) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var paused by remember { mutableStateOf(false) }
    var elapsedMs by remember { mutableLongStateOf(0L) }
    var failed by remember { mutableStateOf(false) }
    var endedByPerson by remember { mutableStateOf(false) }
    var cameraUnavailable by remember { mutableStateOf(false) }
    var freeBytes by remember { mutableStateOf<Long?>(null) }
    var meter by remember { mutableStateOf(RecordingMeter()) }
    var confirmExit by remember { mutableStateOf(false) }

    var camera by remember { mutableStateOf<Camera?>(null) }
    var wide by rememberSaveable { mutableStateOf(false) }
    var smallestZoom by remember { mutableStateOf<Float?>(null) }

    DisposableEffect(backCamera) {
        val future = ProcessCameraProvider.getInstance(context)
        var taken: Preview? = null
        var left = false
        future.addListener({
            // CameraX can answer after the screen has gone, and nobody would close the camera then.
            if (left) return@addListener
            try {
                val provider = future.get()
                provider.unbindAll()
                val preview = matchPreview().also { it.surfaceProvider = previewView.surfaceProvider }
                taken = preview
                camera = provider.bindToLifecycle(lifecycleOwner, if (backCamera) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA, samePicture(preview, videoCapture))
                cameraUnavailable = false
            } catch (error: Exception) {
                cameraUnavailable = true
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            left = true
            camera = null
            // The next camera screen can be open while this one fades out, so this one gives back only what it took itself.
            taken?.let { preview -> runCatching { future.get().unbind(preview, videoCapture) } }
        }
    }
    DisposableEffect(camera, wide) {
        val bound = camera
        val zoom = Observer<ZoomState> {
            smallestZoom = it.minZoomRatio
            bound?.zoomTo(wide)
        }
        val state = Observer<CameraState> { bound?.zoomTo(wide) }
        if (bound == null) smallestZoom = null
        bound?.cameraInfo?.zoomState?.observe(lifecycleOwner, zoom)
        bound?.cameraInfo?.cameraState?.observe(lifecycleOwner, state)
        onDispose {
            bound?.cameraInfo?.zoomState?.removeObserver(zoom)
            bound?.cameraInfo?.cameraState?.removeObserver(state)
        }
    }
    // Leaving the screen ends the recording; the part recorded so far is kept as a file.
    DisposableEffect(Unit) { onDispose { recording?.stop() } }
    LaunchedEffect(Unit) {
        while (true) {
            freeBytes = runCatching { StatFs(context.filesDir.path).availableBytes }.getOrNull()
            delay(5_000)
        }
    }
    if (!cameraUnavailable) {
        val report by rememberUpdatedState(onFilming)
        DisposableEffect(Unit) {
            report(true)
            onDispose { report(false) }
        }
    }
    val view = LocalView.current
    // Compose does not watch the display. The listener below writes its rotation here, and the box of the picture turns with it.
    var displayRotation by remember { mutableStateOf(view.display?.rotation) }
    // The activity is not recreated on rotation (a restart would end the recording), so nothing
    // tells the recorder that the phone was turned. Without this a match filmed after turning
    // the phone is stored sideways. A recording that already runs keeps the rotation it started with.
    var held by remember { mutableStateOf<Int?>(null) }
    fun followRotation() {
        displayRotation = view.display?.rotation
        if (recording != null) return
        recordingRotation(displayRotation, held)?.let { videoCapture.targetRotation = it }
    }
    DisposableEffect(Unit) {
        val displays = context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (view.display?.displayId == displayId) followRotation()
            }
        }
        displays.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        val sensor = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                held = heldRotation(orientation, held)
                followRotation()
            }
        }
        sensor.enable()
        followRotation()
        onDispose {
            displays.unregisterDisplayListener(listener)
            sensor.disable()
        }
    }
    fun endRecording() {
        endedByPerson = true
        recording?.stop()
    }

    // Back is intercepted only while a recording runs, so the system back gesture stays normal otherwise.
    BackHandler(enabled = recording != null) { confirmExit = true }

    RecordOverlay(
        RecordUi(
            recording != null, paused, elapsedMs, if (recording != null) roomLeft(meter, freeBytes, maxBytes) else roomAhead(freeBytes, maxBytes), failed, cameraUnavailable,
            smallestZoom = smallestZoom, wide = wide,
            heldUpright = held?.let { rotation -> view.display?.let { !isWide(rotation, it.naturallyWide) } },
        ),
        onStart = {
            failed = false
            endedByPerson = false
            elapsedMs = 0
            meter = RecordingMeter()
            recording = videoCapture.output.prepareRecording(context, FileOutputOptions.Builder(prepareFile()).setFileSizeLimit(maxBytes).build())
                .start(ContextCompat.getMainExecutor(context)) { event ->
                    when (event) {
                        is VideoRecordEvent.Status -> {
                            elapsedMs = event.recordingStats.recordedDurationNanos / 1_000_000
                            meter = meter.read(elapsedMs, event.recordingStats.numBytesRecorded)
                        }
                        is VideoRecordEvent.Pause -> paused = true
                        is VideoRecordEvent.Resume -> paused = false
                        is VideoRecordEvent.Finalize -> {
                            recording = null
                            paused = false
                            followRotation()
                            val end = earlyEnd(endedByPerson, event.error)
                            // A full phone and the size limit are no fault of the camera. The check of the video names them.
                            failed = end == EarlyEnd.UNKNOWN
                            // The file decides what happens next: whatever was captured is offered for upload.
                            onRecorded(end)
                        }
                    }
                }
        },
        onStop = ::endRecording,
        onPauseResume = { if (paused) recording?.resume() else recording?.pause() },
        onSwitchCamera = { backCamera = !backCamera },
        onBack = { if (recording != null) confirmExit = true else onBack() },
        onWide = { wide = it },
        pictureWide = displayRotation?.let { rotation -> view.display?.let { isWide(rotation, it.naturallyWide) } } ?: (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE),
        preview = { AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize()) },
    )
    if (confirmExit) {
        ConfirmDialog(
            stringResource(R.string.record_exit_title), stringResource(R.string.record_exit_body), stringResource(R.string.record_exit_confirm),
            onConfirm = { confirmExit = false; endRecording() }, onDismiss = { confirmExit = false },
        )
    }
}
