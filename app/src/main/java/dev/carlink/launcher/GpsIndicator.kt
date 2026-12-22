package dev.carlink.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.location.Location
import android.view.View
import kotlin.math.roundToInt

/** A compass referenced to geographic north, not a projected marker on the map image. */
internal class GpsIndicator(context: Context) : View(context) {
    var location: Location? = null
        set(value) {
            field = value
            contentDescription = if (value?.hasBearing() == true) {
                "GPS, курс относительно севера: ${value.bearing.roundToInt()}°"
            } else {
                "GPS, курс не определён"
            }
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arrow = Path().apply {
        moveTo(0f, -13f)
        lineTo(9f, 11f)
        lineTo(0f, 6f)
        lineTo(-9f, 11f)
        close()
    }

    override fun onDraw(canvas: Canvas) {
        val fix = location ?: return
        val scale = minOf(width / 104f, height / 76f)
        canvas.save()
        canvas.translate((width - 104f * scale) / 2f, (height - 76f * scale) / 2f)
        canvas.scale(scale, scale)
        paint.color = 0xf21d242b.toInt()
        paint.style = Paint.Style.FILL
        canvas.drawRoundRect(0f, 0f, 104f, 76f, 20f, 20f, paint)
        paint.color = 0x33ffffff
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        canvas.drawRoundRect(0.5f, 0.5f, 103.5f, 75.5f, 20f, 20f, paint)
        canvas.drawCircle(30f, 38f, 21f, paint)
        paint.style = Paint.Style.FILL
        paint.color = 0xffabe0ff.toInt()
        val bearingKnown = fix.hasBearing() &&
            (!fix.hasBearingAccuracy() || fix.bearingAccuracyDegrees <= 45f)
        if (bearingKnown) {
            canvas.save()
            canvas.translate(30f, 38f)
            canvas.rotate(fix.bearing)
            canvas.drawPath(arrow, paint)
            canvas.restore()
        } else {
            canvas.drawCircle(30f, 38f, 7f, paint)
        }
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 12f
        canvas.drawText("С", 30f, 13f, paint)
        paint.textSize = 15f
        canvas.drawText("GPS", 76f, 34f, paint)
        paint.color = 0xffabe0ff.toInt()
        paint.textSize = 12f
        val detail = if (bearingKnown) "${fix.bearing.roundToInt() % 360}°"
            else if (fix.hasAccuracy()) "±${fix.accuracy.roundToInt()} м" else "—"
        canvas.drawText(detail, 76f, 52f, paint)
        canvas.restore()
    }
}
