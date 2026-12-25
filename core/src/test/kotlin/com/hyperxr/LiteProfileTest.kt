package com.hyperxr

import com.hyperxr.settings.GraphicsSettings
import com.hyperxr.settings.HyperSettings
import com.hyperxr.settings.InferenceBackend
import com.hyperxr.settings.LiteProfile
import com.hyperxr.settings.PerformanceSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteProfileTest {
    @Test fun `a 4 GB phone is lite, a 6 GB phone is not`() {
        val s = HyperSettings()
        assertTrue(LiteProfile.isLite(3_800_000_000L, s))
        assertFalse(LiteProfile.isLite(5_600_000_000L, s))
        assertFalse("unknown RAM changes nothing", LiteProfile.isLite(0L, s))
    }

    @Test fun `lite mode can be turned off`() =
        assertFalse(LiteProfile.isLite(3_800_000_000L, HyperSettings(performance = PerformanceSettings(autoLiteMode = false))))

    @Test fun `lite only lowers, never raises`() {
        val low = HyperSettings(graphics = GraphicsSettings(renderScale = 0.5f), performance = PerformanceSettings(handInferenceHz = 10))
        val l = LiteProfile.lite(low)
        assertEquals(0.5f, l.graphics.renderScale, 0f)
        assertEquals(10, l.performance.handInferenceHz)
        val d = LiteProfile.lite(HyperSettings())
        assertEquals(0.6f, d.graphics.renderScale, 0f)
        assertEquals(InferenceBackend.CPU, d.handTracking.backend)
        assertFalse(d.graphics.npuEnhance)
        assertTrue(d.handTracking.enabled)
    }

    @Test fun `safe start uses nothing that needs the camera`() {
        val s = LiteProfile.safe(HyperSettings())
        assertFalse(s.handTracking.enabled)
        assertFalse(s.controllers.colorController)
        assertFalse(s.graphics.vrBoundary)
    }
}
