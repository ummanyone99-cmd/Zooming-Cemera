package com.smoothzoom.app

import kotlin.math.pow

/** Shared zoom curve used by the live camera and by the editor/exporter. */
object ZoomMath {

    /** Ease-in / ease-out (smootherstep): slow start, fast middle, slow finish. */
    fun smootherStep(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * x * (x * (x * 6f - 15f) + 10f)
    }

    /**
     * Zoom ratio at progress [t] (0..1) going from [from] to [to].
     * The ratio is interpolated exponentially so the *perceived* zoom speed
     * stays even (a linear ramp feels like it rushes at the end).
     */
    fun zoomAt(from: Float, to: Float, t: Float): Float {
        val safeFrom = from.coerceAtLeast(0.01f)
        val safeTo = to.coerceAtLeast(0.01f)
        val e = smootherStep(t)
        return (safeFrom * (safeTo / safeFrom).toDouble().pow(e.toDouble())).toFloat()
    }
}
