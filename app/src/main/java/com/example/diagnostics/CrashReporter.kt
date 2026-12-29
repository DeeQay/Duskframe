package com.example.diagnostics

import android.content.Context
import android.os.Build
import com.example.model.AppJson
import com.example.model.EditParams
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CrashSummary(
    val time: String,
    val exceptionType: String,
    val firstLines: String,
    val fullText: String
)

object CrashReporter {

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var activeProjectId: String? = null

    @Volatile
    private var activeEditParams: EditParams? = null

    fun crashFile(context: Context): File =
        File(File(context.filesDir, "crash"), "last_crash.txt")

    fun setCurrentEditParams(projectId: String?, params: EditParams?) {
        activeProjectId = projectId
        activeEditParams = params
    }

    @Synchronized
    fun install(context: Context) {
        appContext = context.applicationContext ?: context
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is CrashHandler) {
            return
        }
        Thread.setDefaultUncaughtExceptionHandler(CrashHandler(previous))
    }

    fun writeCrashReport(context: Context, thread: Thread, throwable: Throwable) {
        val file = crashFile(context)
        file.parentFile?.mkdirs()

        val timeStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date())
        val pkgInfo = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
        val versionName = pkgInfo?.versionName ?: "1.0"
        val versionCode = pkgInfo?.longVersionCode ?: 1L
        val device = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})"

        val paramsSnapshot = activeEditParams
        val projectSnapshot = activeProjectId
        val paramsJson = if (paramsSnapshot != null) {
            runCatching { AppJson.encodeToString(EditParams.serializer(), paramsSnapshot) }
                .getOrElse { "encode_error: ${it.message}" }
        } else {
            "none"
        }

        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val stackTrace = sw.toString().trimEnd()

        val report = buildString {
            appendLine("Time: $timeStr")
            appendLine("Exception: ${throwable::class.java.name}: ${throwable.message ?: ""}")
            appendLine("Thread: ${thread.name} (id=${thread.id})")
            appendLine("App version: $versionName ($versionCode)")
            appendLine("Device: $device")
            appendLine("Project: ${projectSnapshot ?: "none"}")
            appendLine("EditParams: $paramsJson")
            appendLine("--- Stack trace ---")
            appendLine(stackTrace)
        }
        file.writeText(report)
    }

    fun readLastCrashSummary(context: Context): CrashSummary? {
        val file = crashFile(context)
        if (!file.exists() || file.length() == 0L) return null
        val text = runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val lines = text.lines()
        val time = lines.firstOrNull { it.startsWith("Time:") }?.removePrefix("Time:")?.trim().orEmpty()
        val exceptionLine = lines.firstOrNull { it.startsWith("Exception:") }?.removePrefix("Exception:")?.trim().orEmpty()
        val exceptionType = exceptionLine.substringBefore(':').ifBlank { "Unknown exception" }
        val stackStart = lines.indexOf("--- Stack trace ---")
        val previewSource = if (stackStart >= 0 && stackStart + 1 < lines.size) {
            lines.subList(stackStart + 1, minOf(lines.size, stackStart + 5))
        } else {
            lines.take(4)
        }
        val firstLines = previewSource.joinToString("\n")
        return CrashSummary(
            time = time.ifBlank { "Unknown time" },
            exceptionType = exceptionType,
            firstLines = firstLines,
            fullText = text
        )
    }

    fun clearLastCrash(context: Context) {
        val file = crashFile(context)
        if (file.exists()) {
            file.delete()
        }
    }

    private class CrashHandler(
        private val previous: Thread.UncaughtExceptionHandler?
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            val ctx = appContext
            if (ctx != null) {
                runCatching { writeCrashReport(ctx, t, e) }
            }
            previous?.uncaughtException(t, e)
        }
    }
}
