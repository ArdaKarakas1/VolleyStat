package com.voleybolveveleybol.volleystat.ui

import android.app.Application
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch

/**
 * The stand-in camera leaves nothing to the next test: all tests of this process share one CameraX. That one also keeps the size of
 * the first display it sees, so this class names the display of the other camera tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [NamedProfiles::class], qualifiers = "w411dp-h891dp-xxhdpi")
class StandInCameraTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val camera = StandInCamera(context)

    @After fun stop() = camera.close()

    /** A start that no test waits for closes the camera of a later test. */
    @Test fun aSlowStartIsOverWhenTheCameraCloses() {
        camera.slow(CountDownLatch(1))
        val start = ProcessCameraProvider.getInstance(context)
        assertFalse("CameraX still starts", start.isDone)
        camera.close()
        assertTrue("the start ended with its test", start.isDone)
    }

    @Test fun aSlowStartIsOverBeforeTheNextOneBegins() {
        camera.slow(CountDownLatch(1))
        val start = ProcessCameraProvider.getInstance(context)
        camera.slow(CountDownLatch(1))
        assertTrue("the first start is over", start.isDone)
        assertFalse("the second one still runs", ProcessCameraProvider.getInstance(context).isDone)
    }
}
