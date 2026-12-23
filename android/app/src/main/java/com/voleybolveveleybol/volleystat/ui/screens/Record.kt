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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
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

@Composable
private fun RoundControl(icon: Int, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(56.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape)) {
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

/** Corner brackets that only help the user line the court up. Nothing here claims a detected court. */
@Composable
private fun FramingGuides(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val arm = 28.dp.toPx()
        val stroke = 3.dp.toPx()
        val tint = Color.White.copy(alpha = 0.85f)
        listOf(Offset(0f, 0f) to Offset(1f, 1f), Offset(size.width, 0f) to Offset(-1f, 1f), Offset(0f, size.height) to Offset(1f, -1f), Offset(size.width, size.height) to Offset(-1f, -1f))
            .forEach { (corner, direction) ->
                drawLine(tint, corner, corner.copy(x = corner.x + arm * direction.x), stroke)
                drawLine(tint, corner, corner.copy(y = corner.y + arm * direction.y), stroke)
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

@Composable
private fun roomText(room: RecordingRoom, recording: Boolean): String {
    val space = room.limit == RoomLimit.SPACE
    val gone = room.minutes < 1
    val text = when {
        !recording && !space -> R.string.record_room_size
        !recording && gone -> R.string.record_room_none
        !recording -> if (room.short) R.string.record_room_short else R.string.record_room_space
        gone -> if (space) R.string.record_ending_space else R.string.record_ending_size
        !room.short -> R.string.record_left
        else -> if (space) R.string.record_left_space else R.string.record_left_size
    }
    return stringResource(text, room.roundMinutes)
}

@Composable
private fun RecordMessages(ui: RecordUi, portrait: Boolean, modifier: Modifier = Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (ui.cameraUnavailable) Notice(stringResource(R.string.record_no_camera), Tone.NEGATIVE)
        if (ui.failed) Notice(stringResource(R.string.record_error), Tone.CAUTION)
        val warned = ui.room?.takeIf { it.warns(ui.recording) }
        if (warned != null) Notice(roomText(warned, ui.recording), Tone.CAUTION)
        if (!ui.recording) {
            // The guide asks for a landscape picture; the hint appears only while it can still be followed. The display can
            // lie on its side while the phone stands upright, and the other way round where rotation is locked.
            if (ui.heldUpright ?: portrait) Notice(stringResource(R.string.record_rotate), Tone.CAUTION)
            Text(
                listOfNotNull(
                    R.string.record_ready, R.string.record_no_wide.takeIf { ui.smallestZoom != null && wideRatio(ui.smallestZoom) == null }, R.string.record_keep_open, R.string.record_overlay_note,
                ).map { stringResource(it) }.joinToString("\n"),
                style = MaterialTheme.typography.bodySmall, color = Color.White, textAlign = TextAlign.Center,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        if (ui.room != null && warned == null) {
            Text(
                roomText(ui.room, ui.recording), style = MaterialTheme.typography.bodySmall, color = Color.White,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
            )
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
        modifier = Modifier.size(80.dp).border(4.dp, Color.White, CircleShape).semantics { role = Role.Button },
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
            if (wideRatio != null) LensSwitch(wideRatio, ui.wide, onWide, vertical = !portrait) else Spacer(Modifier.size(56.dp))
        }
    }
    val switch: @Composable () -> Unit = {
        if (ui.recording) {
            Spacer(Modifier.size(56.dp))
        } else {
            RoundControl(R.drawable.ic_cameraswitch, stringResource(R.string.record_switch), onSwitchCamera, enabled = !ui.cameraUnavailable)
        }
    }
    // The brackets live in the free area between the controls so they never sit under a button.
    val guides: @Composable (Modifier) -> Unit = { modifier ->
        if (ui.recording) Spacer(modifier) else FramingGuides(modifier.padding(12.dp))
    }
    val leftInset = WindowInsets.safeDrawing.asPaddingValues().calculateLeftPadding(LocalLayoutDirection.current)
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        // The box has the shape of the recording, so nothing outside the file's picture can show at its edges.
        val shape = if (pictureWide) 16f / 9f else 9f / 16f
        val besidePicture = (maxWidth - minOf(maxWidth, maxHeight * shape)) / 2
        Box(Modifier.align(Alignment.Center).aspectRatio(shape).clipToBounds()) { preview() }
        if (portrait) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    back()
                    Spacer(Modifier.weight(1f))
                    if (ui.recording) TimerChip(ui)
                    Spacer(Modifier.weight(1f))
                    Spacer(Modifier.size(56.dp))
                }
                // The buttons get their room first. The messages share what is left with the brackets and scroll in it. They
                // stand above, because the near corners of the court lie at the lower edge of the picture.
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    RecordMessages(ui, portrait = true, modifier = Modifier.fillMaxWidth())
                    guides(Modifier.weight(1f).fillMaxWidth())
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                    pause()
                    RecordButton(ui, onStart, onStop)
                    switch()
                }
            }
        } else {
            Row(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        back()
                        Spacer(Modifier.weight(1f))
                        if (ui.recording) TimerChip(ui)
                        Spacer(Modifier.weight(1f))
                        Spacer(Modifier.size(56.dp))
                    }
                    RecordMessages(ui, portrait = false, modifier = Modifier.fillMaxWidth())
                    // The buttons keep the brackets off the right edge of the picture. On the left they start where it starts.
                    guides(Modifier.weight(1f).fillMaxWidth().padding(start = (besidePicture - leftInset - 16.dp).coerceAtLeast(0.dp)))
                }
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
        future.addListener({
            try {
                val provider = future.get()
                provider.unbindAll()
                val preview = matchPreview().also { it.surfaceProvider = previewView.surfaceProvider }
                camera = provider.bindToLifecycle(lifecycleOwner, if (backCamera) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA, samePicture(preview, videoCapture))
                cameraUnavailable = false
            } catch (error: Exception) {
                cameraUnavailable = true
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            camera = null
            runCatching { future.get().unbindAll() }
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
                            failed = event.hasError()
                            // The file decides what happens next: whatever was captured is offered for upload.
                            onRecorded(earlyEnd(endedByPerson, event.error))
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
