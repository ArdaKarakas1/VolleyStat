package com.voleybolveveleybol.volleystat.ui

import android.Manifest
import android.app.Application
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.media.CamcorderProfile
import android.media.EncoderProfiles
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Looper
import android.util.Range
import android.util.Size
import androidx.camera.camera2.Camera2Config
import androidx.camera.core.CameraXConfig
import androidx.camera.lifecycle.ProcessCameraProvider
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Resetter
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.shadows.ShadowMediaCodecList
import org.robolectric.shadows.StreamConfigurationMapBuilder
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The recording sizes a phone's maker names for its camera. Robolectric answers only the calls older than Android 12. */
@Implements(CamcorderProfile::class)
class NamedProfiles {
    companion object {
        val sizes = mutableMapOf<Int, Size>()

        @Implementation @JvmStatic
        fun getAll(cameraId: String, quality: Int): EncoderProfiles? = sizes[quality]?.let { size ->
            fun numbers(vararg values: Int) = values.map { ClassParameter(Int::class.javaPrimitiveType, it) }.toTypedArray()
            val video = ReflectionHelpers.callConstructor(
                EncoderProfiles.VideoProfile::class.java,
                *numbers(MediaRecorder.VideoEncoder.H264, size.width, size.height, 30, 17_000_000, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, EncoderProfiles.VideoProfile.YUV_420, 8, EncoderProfiles.VideoProfile.HDR_NONE),
            )
            ReflectionHelpers.callConstructor(
                EncoderProfiles::class.java, *numbers(60, MediaRecorder.OutputFormat.MPEG_4),
                ClassParameter(Array<EncoderProfiles.VideoProfile>::class.java, arrayOf(video)),
                ClassParameter(Array<EncoderProfiles.AudioProfile>::class.java, emptyArray<EncoderProfiles.AudioProfile>()),
            )
        }

        @Implementation @JvmStatic
        fun hasProfile(cameraId: Int, quality: Int): Boolean = quality in sizes

        @Resetter @JvmStatic
        fun reset() = sizes.clear()
    }
}

/**
 * A back camera on the JVM. CameraX reads its facts, chooses the picture sizes with its own code and opens it. The camera never
 * delivers a picture. A test that uses it names [NamedProfiles] in its @Config.
 */
class StandInCamera(private val context: Application) {
    private val cameras get() = shadowOf(context.getSystemService(CameraManager::class.java))

    /**
     * Starts CameraX afresh with a back camera, and with a [front] one of the same make: [recordings] are the sizes for
     * [CamcorderProfile], [zoom] the zoom ratios on Android 11 and later.
     */
    fun open(recordings: Map<Int, Size> = FULL_HD, zoom: Range<Float>? = null, front: Boolean = false): ProcessCameraProvider {
        close()
        shadowOf(context).grantPermissions(Manifest.permission.CAMERA)
        NamedProfiles.sizes += recordings
        cameras.addCamera(BACK, facts(CameraMetadata.LENS_FACING_BACK, zoom))
        if (front) cameras.addCamera(FRONT, facts(CameraMetadata.LENS_FACING_FRONT, zoom))
        ShadowMediaCodecList.addCodec(encoder())
        return started()
    }

    /** CameraX after its start: the start that runs already, or a new one. */
    private fun started(): ProcessCameraProvider {
        val provider = ProcessCameraProvider.getInstance(context)
        val end = System.currentTimeMillis() + 10_000
        while (!provider.isDone) {
            check(System.currentTimeMillis() < end) { "CameraX did not start" }
            idle()
        }
        return provider.get()
    }

    private var slowStart: CountDownLatch? = null

    /** No camera, and a CameraX that starts only when [starts] opens: until then the screen can not say that this machine has none. */
    fun slow(starts: CountDownLatch) {
        close()
        slowStart = starts
        shadowOf(context).grantPermissions(Manifest.permission.CAMERA)
        val pool = Executors.newSingleThreadExecutor()
        ProcessCameraProvider.configureInstance(
            CameraXConfig.Builder.fromConfig(Camera2Config.defaultConfig())
                .setCameraExecutor { task -> pool.execute { starts.await(15, TimeUnit.SECONDS); task.run() } }.build()
        )
    }

    /**
     * Takes the camera away and ends CameraX, which all tests of this process share. `shutdown()` ends only a CameraX that has
     * started. One that still starts it forgets, and that one goes on after its test: Robolectric drops the next try from the
     * queue between two tests, the garbage collector fails the start nobody can end any more, and CameraX answers a failed start
     * by closing the camera that the running test has by then. So a start ends here first.
     */
    fun close() {
        slowStart?.let { starts ->
            slowStart = null
            starts.countDown()
            started()
        }
        ProcessCameraProvider.shutdown().get(5, TimeUnit.SECONDS)
        listOf(BACK, FRONT).forEach { runCatching { cameras.removeCamera(it) } }
        NamedProfiles.sizes.clear()
        ShadowMediaCodecList.reset()
    }

    /** CameraX works on threads of its own and hands its results to the main thread. */
    fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(10)
    }

    private fun facts(facing: Int, zoom: Range<Float>?): CameraCharacteristics {
        val streams = StreamConfigurationMapBuilder.newBuilder().apply {
            PICTURES.forEach { size ->
                addOutputSize(size)
                listOf(ImageFormat.PRIVATE, ImageFormat.YUV_420_888, HAL_JPEG).forEach { addOutputSize(it, size) }
            }
        }.build()
        val facts = ShadowCameraCharacteristics.newCameraCharacteristics()
        shadowOf(facts).run {
            set(CameraCharacteristics.LENS_FACING, facing)
            set(CameraCharacteristics.SENSOR_ORIENTATION, 90)
            set(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE, CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME)
            set(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE, SENSOR)
            set(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE, Size(SENSOR.width(), SENSOR.height()))
            set(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL, CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED)
            set(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP, streams)
            set(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES, intArrayOf(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE))
            set(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES, arrayOf(Range(15, 30), Range(30, 30)))
            set(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM, 8f)
            zoom?.let { set(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE, it) }
        }
        return facts
    }

    private fun encoder(): MediaCodecInfo = MediaCodecInfoBuilder.newBuilder().setName("stand-in.avc.encoder").setIsEncoder(true).setCapabilities(
        MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 1080)).setIsEncoder(true)
            .setProfileLevels(arrayOf(MediaCodecInfo.CodecProfileLevel().apply { profile = MediaCodecInfo.CodecProfileLevel.AVCProfileHigh; level = MediaCodecInfo.CodecProfileLevel.AVCLevel51 }))
            .setColorFormats(intArrayOf(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)).build()
    ).build()

    companion object {
        private const val BACK = "0"
        private const val FRONT = "1"
        /** The number under which a camera lists its JPEG sizes to Android. */
        private const val HAL_JPEG = 0x21
        /** A 4:3 sensor, as phones have. */
        val SENSOR = Rect(0, 0, 4000, 3000)
        private val PICTURES = listOf(
            Size(4000, 3000), Size(1920, 1440), Size(1920, 1080), Size(1440, 1080), Size(1280, 960), Size(1280, 720), Size(720, 480), Size(640, 480), Size(640, 360), Size(320, 240),
        )
        val HD = mapOf(CamcorderProfile.QUALITY_720P to Size(1280, 720), CamcorderProfile.QUALITY_480P to Size(720, 480))
        val FULL_HD = HD + (CamcorderProfile.QUALITY_1080P to Size(1920, 1080))
    }
}
