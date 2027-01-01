package com.hyperxr.settings

/**
 * What an XR session runs with on phones that cannot take everything (applied to the session,
 * never saved): [lite] for phones with about 4 GB of RAM or less, [safe] after a session that
 * closed by itself while starting.
 */
object LiteProfile {
    /** A "4 GB" phone reports 3.6 to 3.9e9 bytes, a "6 GB" one more than 5.4e9. */
    const val LOW_RAM_BYTES = 4_500_000_000L
    /** Camera picture width limit in lite mode (the passthrough otherwise uses the camera's largest). */
    const val CAMERA_MAX_WIDTH = 1280

    fun isLite(totalRamBytes: Long, s: HyperSettings): Boolean = s.performance.autoLiteMode && totalRamBytes in 1 until LOW_RAM_BYTES

    /** Smaller eye buffers, no neural camera enhancement, hands on the CPU at a rate it can hold. */
    fun lite(s: HyperSettings): HyperSettings = s.copy(
        graphics = s.graphics.copy(renderScale = minOf(s.graphics.renderScale, 0.6f), npuEnhance = false, vrBoundary = false),
        performance = s.performance.copy(handInferenceHz = minOf(s.performance.handInferenceHz, 15)),
        handTracking = s.handTracking.copy(backend = InferenceBackend.CPU, useArCoreDepth = false),
    )

    /** The least that still is a VR session: no camera and nothing that needs it. */
    fun safe(s: HyperSettings): HyperSettings = lite(s).let {
        it.copy(handTracking = it.handTracking.copy(enabled = false), controllers = it.controllers.copy(colorController = false))
    }
}
