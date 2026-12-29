package com.voleybolveveleybol.volleystat.ui.screens

import android.util.Rational
import android.view.Display
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraState
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import com.voleybolveveleybol.volleystat.model.EarlyEnd
import com.voleybolveveleybol.volleystat.model.TARGET_VIDEO_BIT_RATE

/** The recorder of a match: Full HD when the phone offers it, the next lower quality otherwise, at a rate that lets a match fit into one file. */
internal fun matchVideo(): VideoCapture<Recorder> = VideoCapture.withOutput(
    Recorder.Builder().setQualitySelector(QualitySelector.fromOrderedList(listOf(Quality.FHD, Quality.HD, Quality.SD), FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
        .setTargetVideoEncodingBitRate(TARGET_VIDEO_BIT_RATE).build()
)

/** The picture on the screen. CameraX prefers 4:3 for it unless it is asked for the shape of the recording. */
internal fun matchPreview(): Preview = Preview.Builder()
    .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).build()).build()

/**
 * Binds the screen and the file to one picture. The captain moves the tripod until the near corners stand at the lower edge of
 * the preview, so the preview must not show a row that the file does not hold.
 *
 * Full HD and HD are 16:9, and so is the preview. The view port covers a phone whose best recording is SD: that size is 3:2 or
 * 4:3, and both streams are then cut to the part they share. Two streams of the same shape share everything, so nothing is cut
 * and the phone does no extra work through a whole match. FIT ignores the ratio and the rotation the view port asks for.
 */
internal fun samePicture(preview: Preview, video: VideoCapture<Recorder>): UseCaseGroup = UseCaseGroup.Builder()
    .addUseCase(preview).addUseCase(video)
    .setViewPort(ViewPort.Builder(Rational(16, 9), Surface.ROTATION_0).setScaleType(ViewPort.FIT).build()).build()

/**
 * The ratio of the wide lens behind the smallest zoom ratio a camera reports, or null when it has none. A camera that only cuts its
 * picture reports 1. A ratio the screen would write as 1x is no choice for anybody.
 */
internal fun wideRatio(smallest: Float): Float? = smallest.takeIf { it < 0.95f }

/**
 * Brings the open camera to the chosen lens, for the screen and the file alike. CameraX goes back to 1x each time a camera closes, and a
 * closed camera refuses a ratio, so this runs on every change of the camera's state and of its zoom.
 */
internal fun Camera.zoomTo(wide: Boolean) {
    val zoom = cameraInfo.zoomState.value ?: return
    val ratio = if (wide) wideRatio(zoom.minZoomRatio) ?: 1f else 1f
    if (cameraInfo.cameraState.value?.type == CameraState.Type.OPEN && zoom.zoomRatio != ratio) cameraControl.setZoomRatio(ratio)
}

/**
 * What the app can say about the end of a recording. The person ends it with the stop button or in the exit question, and CameraX
 * then tells of no reason. The app names only a full phone and the size limit. Behind every other end can stand a call, the power button,
 * another app, the camera itself or a screen that Android builds again, and the app does not know which.
 */
internal fun earlyEnd(endedByPerson: Boolean, error: Int): EarlyEnd? = when {
    endedByPerson -> null
    error == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE -> EarlyEnd.SPACE
    error == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED -> EarlyEnd.SIZE_LIMIT
    else -> EarlyEnd.UNKNOWN
}

/**
 * How the phone is held, as a Surface.ROTATION_ value, from the [degrees] of an OrientationEventListener. A phone that lies flat
 * has no upper edge, so the answer stays what it was [before].
 */
internal fun heldRotation(degrees: Int, before: Int?): Int? = when (degrees) {
    OrientationEventListener.ORIENTATION_UNKNOWN -> before
    in 45 until 135 -> Surface.ROTATION_270
    in 135 until 225 -> Surface.ROTATION_180
    in 225 until 315 -> Surface.ROTATION_90
    else -> Surface.ROTATION_0
}

/** True when the long edge lies level in this rotation. Phones are tall in ROTATION_0, and some tablets are [naturallyWide]. */
internal fun isWide(rotation: Int, naturallyWide: Boolean): Boolean =
    (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) != naturallyWide

/** The shape of the display in ROTATION_0. A display mode keeps its size when the display turns. */
internal val Display.naturallyWide: Boolean get() = mode.let { it.physicalWidth > it.physicalHeight }

/**
 * The rotation the next recording is stored with, or null when nobody knows it. The camera screen asks Android for a wide display, so
 * the [display] lies on its side on every phone, also under one that stands upright. A large screen may ignore the request and stay
 * tall under a device that lies on its side. The way the phone is [held] is what the lens sees, so it decides as soon as the phone
 * feels it. Until then, and on a phone without the sensor, the display is all there is.
 */
internal fun recordingRotation(display: Int?, held: Int?): Int? = held ?: display
