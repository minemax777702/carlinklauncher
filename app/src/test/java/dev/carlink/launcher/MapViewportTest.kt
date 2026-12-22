package dev.carlink.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class MapViewportTest {
    @Test fun matchingDimensionsRequireNoScale() {
        assertEquals(1f, MapViewport.coverScale(1280f, 720f, 1280f, 720f, 0f), 0.0001f)
    }

    @Test fun expandedViewportUsesUniformCoverScale() {
        assertEquals(1.6f, MapViewport.coverScale(1280f, 720f, 800f, 720f, 0f), 0.0001f)
    }

    @Test fun everyCornerRemainsCoveredAtAnyAngle() {
        for (angle in -180..180 step 5) {
            val scale = MapViewport.coverScale(1280f, 720f, 960f, 720f, angle.toFloat())
            val radians = Math.toRadians(angle.toDouble())
            for (x in listOf(-640.0, 640.0)) {
                for (y in listOf(-360.0, 360.0)) {
                    val sourceX = (x * cos(radians) + y * sin(radians)) / scale
                    val sourceY = (-x * sin(radians) + y * cos(radians)) / scale
                    assertTrue(abs(sourceX) <= 480.001)
                    assertTrue(abs(sourceY) <= 360.001)
                }
            }
        }
    }
}
