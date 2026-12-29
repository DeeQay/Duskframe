package com.example.math

import java.util.Locale

object FormatUtils {
    fun intString(value: Int): String = String.format(Locale.US, "%d", value)

    fun decimal(value: Float, decimals: Int = 2): String =
        String.format(Locale.US, "%.${decimals}f", value)

    fun fileSize(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b < 1024L -> String.format(Locale.US, "%d B", b)
            b < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", b / 1024.0)
            b < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
        }
    }
}
