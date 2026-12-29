package com.example.imaging

import android.content.Context
import android.graphics.Rect
import android.view.WindowManager
import com.example.math.SizeInt
import kotlin.math.max
import kotlin.math.min

object ScreenMetrics {
    /**
     * Reads physical screen pixels in portrait from WindowManager.maximumWindowMetrics.bounds.
     * W = short side, H = long side. Never cached across launches.
     */
    fun getPortraitScreenSize(context: Context): SizeInt {
        val wm = context.getSystemService(WindowManager::class.java)
        val bounds: Rect? = wm?.maximumWindowMetrics?.bounds
        if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
            val shortSide = min(bounds.width(), bounds.height()).coerceAtLeast(320)
            val longSide = max(bounds.width(), bounds.height()).coerceAtLeast(480)
            return SizeInt(shortSide, longSide)
        }
        val dm = context.resources.displayMetrics
        val shortSide = min(dm.widthPixels, dm.heightPixels).coerceAtLeast(1080)
        val longSide = max(dm.widthPixels, dm.heightPixels).coerceAtLeast(2400)
        return SizeInt(shortSide, longSide)
    }
}
