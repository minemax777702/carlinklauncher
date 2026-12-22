package dev.carlink.launcher

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal object MapViewport {
    /** Uniform scale that keeps all four viewport corners inside the rotated image. */
    fun coverScale(width: Float, height: Float, sourceWidth: Float, sourceHeight: Float, degrees: Float): Float {
        val angle = Math.toRadians(degrees.toDouble())
        val cosine = abs(cos(angle))
        val sine = abs(sin(angle))
        return maxOf(
            (width * cosine + height * sine) / sourceWidth,
            (width * sine + height * cosine) / sourceHeight
        ).toFloat()
    }
}
