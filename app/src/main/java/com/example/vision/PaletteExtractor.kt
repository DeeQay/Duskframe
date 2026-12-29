package com.example.vision

import android.graphics.Bitmap
import androidx.palette.graphics.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object PaletteExtractor {
    /**
     * Extracts up to 3 auto vignette swatches from photo: dark muted, dark vibrant, muted (skip missing).
     */
    suspend fun extractVignetteSwatches(bitmap: Bitmap): List<Long> = withContext(Dispatchers.Default) {
        val palette = Palette.from(bitmap).maximumColorCount(16).generate()
        val primary = listOfNotNull(
            palette.darkMutedSwatch?.rgb?.let(::toUnsignedOpaqueArgb),
            palette.darkVibrantSwatch?.rgb?.let(::toUnsignedOpaqueArgb),
            palette.mutedSwatch?.rgb?.let(::toUnsignedOpaqueArgb)
        ).distinct()
        if (primary.isNotEmpty()) return@withContext primary

        val fallback = buildList {
            palette.dominantSwatch?.rgb?.let { add(darkenForVignette(it)) }
            palette.vibrantSwatch?.rgb?.let { add(darkenForVignette(it)) }
            palette.lightMutedSwatch?.rgb?.let { add(darkenForVignette(it)) }
            if (isEmpty()) {
                val swatches = palette.swatches.ifEmpty {
                    Palette.from(bitmap).maximumColorCount(16).clearFilters().generate().swatches
                }
                swatches
                    .sortedByDescending { it.population }
                    .take(3)
                    .forEach { add(darkenForVignette(it.rgb)) }
            }
        }
        fallback.distinct().take(3)
    }

    private fun toUnsignedOpaqueArgb(rgb: Int): Long =
        (rgb.toLong() and 0x00FFFFFFL) or 0xFF000000L

    private fun darkenForVignette(rgb: Int): Long {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(rgb, hsv)
        hsv[2] = hsv[2].coerceAtMost(0.45f)
        return (android.graphics.Color.HSVToColor(0xFF, hsv).toLong() and 0x00FFFFFFL) or 0xFF000000L
    }
}
