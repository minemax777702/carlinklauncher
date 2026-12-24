package dev.carlink.launcher

import android.app.ActivityOptions
import androidx.car.app.*
import androidx.car.app.constraints.IConstraintHost
import androidx.car.app.serialization.Bundleable
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.car.app.navigation.model.PanModeDelegate
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.TemplateWrapper
import android.os.IBinder
import android.os.Parcel
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.view.*
import android.widget.*

/* Lucide 0.468.0
ISC License

Copyright (c) for portions of Lucide are held by Cole Bemis 2013-2022 as part of Feather (MIT). All other copyright (c) for Lucide are held by Lucide Contributors 2022.

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted, provided that the above
copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
*/
internal class Lucide(name:String,private val size:Int,filled:Boolean=false):android.graphics.drawable.Drawable(){
    private val path=androidx.core.graphics.PathParser.createPathFromPathData(paths.getValue(name))!!
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{
        color=Color.WHITE; style=if(filled)Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE; strokeWidth=2f
        strokeCap=Paint.Cap.ROUND; strokeJoin=Paint.Join.ROUND
    }
    override fun draw(canvas:Canvas){
        canvas.save()
        canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
        canvas.scale(bounds.width()/24f,bounds.height()/24f)
        canvas.drawPath(path,paint)
        canvas.restore()
    }
    override fun getIntrinsicWidth()=size
    override fun getIntrinsicHeight()=size
    override fun setAlpha(alpha:Int){paint.alpha=alpha;invalidateSelf()}
    override fun setColorFilter(filter:ColorFilter?){paint.colorFilter=filter;invalidateSelf()}
    override fun getOpacity()=PixelFormat.TRANSLUCENT
    companion object{
        private val paths=mapOf(
            "house" to "M15 21v-8a1 1 0 0 0-1-1h-4a1 1 0 0 0-1 1v8 M3 10a2 2 0 0 1 .709-1.528l7-5.999a2 2 0 0 1 2.582 0l7 5.999A2 2 0 0 1 21 10v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z",
            "map" to "M14.106 5.553a2 2 0 0 0 1.788 0l3.659-1.83A1 1 0 0 1 21 4.619v12.764a1 1 0 0 1-.553.894l-4.553 2.277a2 2 0 0 1-1.788 0l-4.212-2.106a2 2 0 0 0-1.788 0l-3.659 1.83A1 1 0 0 1 3 19.381V6.618a1 1 0 0 1 .553-.894l4.553-2.277a2 2 0 0 1 1.788 0z M15 5.764v15 M9 3.236v15",
            "music" to "M9 18V5l12-2v13 M3 18a3 3 0 1 0 6 0a3 3 0 1 0 -6 0 M15 16a3 3 0 1 0 6 0a3 3 0 1 0 -6 0",
            "settings" to "M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0",
            "phone" to "M22 16.92v3a2 2 0 0 1-2.18 2 19.79 19.79 0 0 1-8.63-3.07 19.5 19.5 0 0 1-6-6 19.79 19.79 0 0 1-3.07-8.67A2 2 0 0 1 4.11 2h3a2 2 0 0 1 2 1.72 12.84 12.84 0 0 0 .7 2.81 2 2 0 0 1-.45 2.11L8.09 9.91a16 16 0 0 0 6 6l1.27-1.27a2 2 0 0 1 2.11-.45 12.84 12.84 0 0 0 2.81.7A2 2 0 0 1 22 16.92z",
            "locate-fixed" to "M2 12h3 M19 12h3 M12 2v3 M12 19v3 M5 12a7 7 0 1 0 14 0a7 7 0 1 0 -14 0 M10 12a2 2 0 1 0 4 0a2 2 0 1 0 -4 0",
            "search" to "M11 3a8 8 0 1 0 0 16a8 8 0 1 0 0-16 M21 21l-4.35-4.35",
            "delete" to "M10 5a2 2 0 0 0-1.6.8L3 12l5.4 6.2A2 2 0 0 0 10 19h10a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2ZM12 9l6 6M18 9l-6 6",
            "space" to "M22 12v2a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V12",
            "arrow-up" to "M5 12l7-7 7 7M12 19V5",
            "sun" to "M12 2v2 M12 20v2 m4.93 4.93 1.41 1.41 m17.66 17.66 1.41 1.41 M2 12h2 M20 12h2 m6.34 17.66-1.41 1.41 m19.07 4.93-1.41 1.41 M8 12 a4 4 0 1 0 8 0 a4 4 0 1 0 -8 0",
            "moon" to "M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9Z",
            "cloud-sun" to "M12 2v2 m4.93 4.93 1.41 1.41 M20 12h2 m19.07 4.93-1.41 1.41 M15.947 12.65a4 4 0 0 0-5.925-4.128 M13 22H7a5 5 0 1 1 4.9-6H13a3 3 0 0 1 0 6Z",
            "cloud-moon" to "M10.188 8.5A6 6 0 0 1 16 4a1 1 0 0 0 6 6 6 6 0 0 1-3 5.197 M13 16a3 3 0 1 1 0 6H7a5 5 0 1 1 4.9-6Z",
            "cloud" to "M17.5 19H9a7 7 0 1 1 6.71-9h1.79a4.5 4.5 0 1 1 0 9Z",
            "cloud-fog" to "M4 14.899A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 2.5 8.242 M16 17H7 M17 21H9",
            "cloud-drizzle" to "M4 14.899A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 2.5 8.242 M8 19v1 M8 14v1 M16 19v1 M16 14v1 M12 21v1 M12 16v1",
            "cloud-rain" to "M4 14.899A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 2.5 8.242 M16 14v6 M8 14v6 M12 16v6",
            "cloud-snow" to "M4 14.899A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 2.5 8.242 M8 15h.01 M8 19h.01 M12 17h.01 M12 21h.01 M16 15h.01 M16 19h.01",
            "cloud-lightning" to "M6 16.326A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 .5 8.973 m13 12-3 5h4l-3 5",
            "wind" to "M12.8 19.6A2 2 0 1 0 14 16H2 M17.5 8a2.5 2.5 0 1 1 2 4H2 M9.8 4.4A2 2 0 1 1 11 8H2",
            "droplet" to "M12 22a7 7 0 0 0 7-7c0-2-1-3.9-3-5.5s-3.5-4-4-6.5c-.5 2.5-2 4.9-4 6.5C6 11.1 5 13 5 15a7 7 0 0 0 7 7z",
            "gauge" to "m12 14 4-4 M3.34 19a10 10 0 1 1 17.32 0",
            "umbrella" to "M22 12a10.06 10.06 1 0 0-20 0Z M12 12v8a2 2 0 0 0 4 0 M12 2v1",
            "refresh-cw" to "M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8 M21 3v5h-5 M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16 M8 16H3v5",
            "power" to "M12 2v10 M18.4 6.6a9 9 0 1 1-12.77.04",
            "image" to "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Z M7 9a2 2 0 1 0 4 0a2 2 0 1 0-4 0 M21 15l-3.086-3.086a2 2 0 0 0-2.828 0L6 21",
            "palette" to "M12 2C6.5 2 2 6.5 2 12s4.5 10 10 10c.926 0 1.648-.746 1.648-1.688 0-.437-.18-.835-.437-1.125-.29-.289-.438-.652-.438-1.125a1.64 1.64 0 0 1 1.668-1.668h1.996c3.051 0 5.555-2.503 5.555-5.554C21.965 6.012 17.461 2 12 2z M13.5 6.5h.01 M17.5 10.5h.01 M8.5 7.5h.01 M6.5 12.5h.01",
            "thermometer" to "M14 4v10.54a4 4 0 1 1-4 0V4a2 2 0 0 1 4 0Z",
            "bell" to "M10.268 21a2 2 0 0 0 3.464 0 M3.262 15.326A1 1 0 0 0 4 17h16a1 1 0 0 0 .74-1.673C19.41 13.956 18 12.499 18 8A6 6 0 0 0 6 8c0 4.499-1.411 5.956-2.738 7.326",
            "cloud-off" to "m2 2 20 20 M5.782 5.782A7 7 0 0 0 9 19h8.5a4.5 4.5 0 0 0 1.307-.193 M21.532 16.5A4.5 4.5 0 0 0 17.5 10h-1.79A7.008 7.008 0 0 0 10 5.07",
            "chevron-down" to "M6 9l6 6 6-6",
            "chevron-up" to "M18 15l-6-6-6 6",
            "columns-2" to "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z M12 3v18",
            "layout-grid" to "M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z",
            "chevron-left" to "M15 18l-6-6 6-6",
            "plus" to "M12 5v14 M5 12h14",
            "minus" to "M5 12h14",
            "bookmark" to "M6 4a1 1 0 0 1 1-1h10a1 1 0 0 1 1 1v17l-6-4-6 4z",
            "history" to "M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8 M3 3v5h5 M12 7v5l4 2",
            "circle-x" to "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20 M15 9l-6 6 M9 9l6 6",
            "route" to "M6 16a2 2 0 1 0 0 4a2 2 0 1 0 0-4 M18 4a2 2 0 1 0 0 4a2 2 0 1 0 0-4 M8 18h8.5a3 3 0 0 0 0-6h-9a3 3 0 0 1 0-6H16",
            "list" to "M8 6h13 M8 12h13 M8 18h13 M3 6h.01 M3 12h.01 M3 18h.01",
            "traffic-cone" to "M9.3 7l-4.3 13 M14.7 7l4.3 13 M9.3 7l1.5-4.3a1.3 1.3 0 0 1 2.4 0L14.7 7 M8 11h8 M6.5 15h11 M3 20h18v2H3z",
            "bluetooth" to "M6.5 6.5l11 11L12 23V1l5.5 5.5-11 11",
            "usb" to "M12 17v-14 M9 6l3-3 3 3 M12 14l-6-4V8 M12 16l6-4V9 M5 7a1 1 0 1 0 2 0a1 1 0 1 0 -2 0 M17 7h2v2h-2z M10 19a2 2 0 1 0 4 0a2 2 0 1 0 -4 0",
            "wifi" to "M2 8.82a15 15 0 0 1 20 0 M5 12.86a10 10 0 0 1 14 0 M8.5 16.5a5 5 0 0 1 7 0 M12 20h.01",
            "signal-zero" to "M2 20h.01",
            "signal-low" to "M2 20h.01 M7 20v-4",
            "signal-medium" to "M2 20h.01 M7 20v-4 M12 20v-8",
            "signal-high" to "M2 20h.01 M7 20v-4 M12 20v-8 M17 20V8",
            "signal" to "M2 20h.01 M7 20v-4 M12 20v-8 M17 20V8 M22 20V4",
            "move" to "M12 3v18 M3 12h18 M9 6l3-3 3 3 M9 18l3 3 3-3 M6 9l-3 3 3 3 M18 9l3 3-3 3",
            "skip-back" to "M19 20 9 12 19 4v16Z M5 19V5",
            "skip-forward" to "M5 4l10 8-10 8V4Z M19 5v14",
            "heart" to "M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78l1.06 1.06L12 21.23l7.78-7.78 1.06-1.06a5.5 5.5 0 0 0 0-7.78Z",
            "heart-off" to "M3 3l18 18 M10 5a5.5 5.5 0 0 1 2 1.7L13 5.6a5.5 5.5 0 0 1 7.8 7.8L18 16 M4 8a5.5 5.5 0 0 0 .2 5.4L12 21l3-3",
            "repeat" to "M17 2l4 4-4 4 M3 11V9a3 3 0 0 1 3-3h15 M7 22l-4-4 4-4 M21 13v2a3 3 0 0 1-3 3H3",
            "shuffle" to "M2 5h2.5a5 5 0 0 1 4.2 2.3l6.6 9.4a5 5 0 0 0 4.2 2.3H22 M18 15l4 4-4 4 M2 19h2.5a5 5 0 0 0 4.2-2.3l1-1.4 M14.3 8.7l1-1.4A5 5 0 0 1 19.5 5H22 M18 1l4 4-4 4",
            "download" to "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4 M7 10l5 5 5-5 M12 15V3",
            "timer" to "M10 2h4 M12 14l3-3 M12 14m-8 0a8 8 0 1 0 16 0a8 8 0 1 0-16 0",
            "share" to "M12 16V3 M7 8l5-5 5 5 M4 13v6a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-6",
            "rewind" to "M11 19 2 12l9-7v14Z M22 19l-9-7 9-7v14Z",
            "fast-forward" to "M2 5l9 7-9 7V5Z M13 5l9 7-9 7V5Z",
            "square" to "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Z",
            "star" to "M12 3l2.8 5.7 6.2.9-4.5 4.4 1.1 6.2L12 17.3l-5.6 2.9 1.1-6.2L3 9.6l6.2-.9L12 3Z",
            "list-music" to "M3 6h12 M3 10h12 M3 14h8 M17 18V8l5-2v10 M13 18a2 2 0 1 0 4 0a2 2 0 1 0 -4 0 M18 16a2 2 0 1 0 4 0a2 2 0 1 0 -4 0",
            "audio-lines" to "M2 10v4 M6 6v12 M10 3v18 M14 8v8 M18 5v14 M22 10v4",
            "play" to "M6 3 20 12 6 21 6 3Z",
            "pause" to "M7 4h2q1 0 1 1v14q0 1 -1 1h-2q-1 0 -1 -1V5q0 -1 1 -1Z M15 4h2q1 0 1 1v14q0 1 -1 1h-2q-1 0 -1 -1V5q0 -1 1 -1Z"
        )
    }
}
