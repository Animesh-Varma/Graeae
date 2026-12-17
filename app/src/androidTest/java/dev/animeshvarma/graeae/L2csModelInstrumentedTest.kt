package dev.animeshvarma.graeae

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.animeshvarma.graeae.ml.FaceBounds
import dev.animeshvarma.graeae.ml.L2csGazeEstimator
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class L2csModelInstrumentedTest {

    @Test
    fun heavyModelLoadsAndRunsOnSampleImage() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val testAssets = instrumentation.context.assets
        val bitmap = testAssets.open("l2cs_sample.png").use {
            BitmapFactory.decodeStream(it)
        }
        assertNotNull("sample asset decoded", bitmap)
        val eyesOpen = L2csGazeEstimator(target).use { estimator ->
            val sample = estimator.estimate(
                bitmap!!,
                FaceBounds(left = 0.30f, top = 0.20f, right = 0.70f, bottom = 0.80f),
                eyesOpen = true
            )
            assertNotNull("model produced a gaze sample", sample)
            sample!!.eyesOpen
        }
        assertTrue(eyesOpen)
    }
}
