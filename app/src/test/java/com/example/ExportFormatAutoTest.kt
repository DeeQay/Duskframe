package com.example

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppSettings
import com.example.data.ExportFormat
import com.example.data.LoadedProject
import com.example.data.SettingsRepository
import com.example.export.WallpaperExporter
import com.example.math.SizeInt
import com.example.model.EditParams
import com.example.model.ProjectMeta
import com.example.ui.SettingsViewModel
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.VignetteWallTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExportFormatAutoTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun writeTempSource(app: Application, name: String, bytes: ByteArray): File {
        val dir = File(app.cacheDir, "export_format_test_${System.nanoTime()}").apply { mkdirs() }
        return File(dir, name).apply { writeBytes(bytes) }
    }

    private fun makeProject(sourceFile: File): LoadedProject {
        val dir = sourceFile.parentFile!!
        return LoadedProject(
            id = "test_proj",
            folder = dir,
            sourceFile = sourceFile,
            maskFile = File(dir, "mask.png"),
            thumbFile = File(dir, "thumb.jpg"),
            params = EditParams(),
            meta = ProjectMeta(
                id = "test_proj",
                createdAt = 1L,
                updatedAt = 1L,
                sourceWidth = 240,
                sourceHeight = 320
            )
        )
    }

    private fun makeSolidBitmap(w: Int = 240, h: Int = 320): Bitmap {
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xFF336699.toInt())
        }
    }

    private fun pngBytes(): ByteArray {
        val bmp = makeSolidBitmap()
        return try {
            ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray().also {
                assertTrue("PNG fixture must have PNG signature", it.size >= 8 && it[0] == 0x89.toByte() && it[1] == 0x50.toByte())
            }
        } finally {
            bmp.recycle()
        }
    }

    private fun jpegBytes(): ByteArray {
        val bmp = makeSolidBitmap()
        return try {
            ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray().also {
                assertTrue("JPEG fixture must have JPEG signature", it.size >= 3 && it[0] == 0xFF.toByte() && it[1] == 0xD8.toByte())
            }
        } finally {
            bmp.recycle()
        }
    }

    private fun webpBytes(): ByteArray {
        val bmp = makeSolidBitmap()
        return try {
            ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.WEBP_LOSSY, 90, it) }.toByteArray().also {
                assertTrue(
                    "WebP fixture must have RIFF/WEBP signature",
                    it.size >= 12 &&
                        it[0] == 'R'.code.toByte() && it[1] == 'I'.code.toByte() &&
                        it[2] == 'F'.code.toByte() && it[3] == 'F'.code.toByte() &&
                        it[8] == 'W'.code.toByte() && it[9] == 'E'.code.toByte() &&
                        it[10] == 'B'.code.toByte() && it[11] == 'P'.code.toByte()
                )
            }
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun `default export format is AUTO`() {
        assertEquals(ExportFormat.AUTO, AppSettings().exportFormat)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = SettingsRepository(app)
        val settings = runBlocking { repo.currentSettings() }
        assertEquals(ExportFormat.AUTO, settings.exportFormat)
    }

    @Test
    fun `stored JPEG_95 preference continues to load as JPEG_95`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = SettingsRepository(app)
        runBlocking {
            repo.setExportFormat(ExportFormat.JPEG_95)
            assertEquals(ExportFormat.JPEG_95, repo.currentSettings().exportFormat)
            repo.setExportFormat(ExportFormat.PNG)
            assertEquals(ExportFormat.PNG, repo.currentSettings().exportFormat)
            repo.setExportFormat(ExportFormat.AUTO)
            assertEquals(ExportFormat.AUTO, repo.currentSettings().exportFormat)
        }
    }

    @Test
    fun `resolveFormat maps AUTO to PNG for PNG, JPEG for JPEG and other formats, and respects explicit overrides`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pngFile = writeTempSource(app, "source_png", pngBytes())
        val jpgFile = writeTempSource(app, "source_jpg", jpegBytes())
        val webpFile = writeTempSource(app, "source_webp", webpBytes())
        val gifFile = writeTempSource(app, "source_gif", "GIF89a\u0001\u0000\u0001\u0000".toByteArray())
        val bmpFile = writeTempSource(app, "source_bmp", byteArrayOf(0x42, 0x4D, 0x36, 0x00, 0x00, 0x00))
        val emptyFile = writeTempSource(app, "source_empty", ByteArray(0))
        val missingFile = File(pngFile.parentFile, "does_not_exist")
        try {
            assertEquals(ExportFormat.PNG, WallpaperExporter.resolveFormat(ExportFormat.AUTO, pngFile))
            assertEquals(ExportFormat.JPEG_95, WallpaperExporter.resolveFormat(ExportFormat.AUTO, jpgFile))
            assertEquals(ExportFormat.JPEG_95, WallpaperExporter.resolveFormat(ExportFormat.AUTO, webpFile))
            assertEquals(ExportFormat.JPEG_95, WallpaperExporter.resolveFormat(ExportFormat.AUTO, gifFile))
            assertEquals(ExportFormat.JPEG_95, WallpaperExporter.resolveFormat(ExportFormat.AUTO, bmpFile))
            assertEquals(ExportFormat.JPEG_95, WallpaperExporter.resolveFormat(ExportFormat.AUTO, emptyFile))
            assertEquals(ExportFormat.JPEG_95, WallpaperExporter.resolveFormat(ExportFormat.AUTO, missingFile))
            assertEquals(ExportFormat.JPEG_95, WallpaperExporter.resolveFormat(ExportFormat.AUTO, null))

            assertEquals(ExportFormat.PNG, WallpaperExporter.resolveFormat(ExportFormat.PNG, jpgFile))
            assertEquals(ExportFormat.JPEG_95, WallpaperExporter.resolveFormat(ExportFormat.JPEG_95, pngFile))
        } finally {
            pngFile.parentFile?.deleteRecursively()
            jpgFile.parentFile?.deleteRecursively()
            webpFile.parentFile?.deleteRecursively()
            gifFile.parentFile?.deleteRecursively()
            bmpFile.parentFile?.deleteRecursively()
            emptyFile.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun `exportProjectToGalleryWithRenderer in AUTO mode emits PNG for PNG input and JPEG for JPEG or WEBP input`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowResolver = shadowOf(app.contentResolver)

        val pngFile = writeTempSource(app, "source", pngBytes())
        val jpgFile = writeTempSource(app, "source", jpegBytes())
        val webpFile = writeTempSource(app, "source", webpBytes())
        val fakeOut = File(app.cacheDir, "media_out_${System.nanoTime()}").apply { mkdirs() }
        try {
            val fileProvider = object : ContentProvider() {
                private val seq = AtomicInteger(1)
                val inserted = mutableMapOf<Uri, ContentValues>()
                val backingFiles = mutableMapOf<Uri, File>()
                override fun onCreate(): Boolean = true
                override fun insert(uri: Uri, values: ContentValues?): Uri {
                    val outUri = Uri.withAppendedPath(uri, seq.getAndIncrement().toString())
                    inserted[outUri] = ContentValues(values)
                    val f = File(fakeOut, "${seq.get()}.bin")
                    backingFiles[outUri] = f
                    shadowResolver.registerOutputStream(outUri, FileOutputStream(f))
                    return outUri
                }
                override fun query(
                    uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?
                ): Cursor? = null
                override fun getType(uri: Uri): String? = inserted[uri]?.getAsString(MediaStore.Images.Media.MIME_TYPE)
                override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = 1
                override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int = 1
            }
            ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, fileProvider)

            val renderStub: suspend (
                Int, Int, Bitmap, Bitmap?, Bitmap?, Bitmap?, EditParams,
                com.example.math.Mat3, com.example.math.Mat3, Boolean
            ) -> Bitmap = { _, _, _, _, _, _, _, _, _, _ -> makeSolidBitmap() }

            val pngResult = runBlocking {
                WallpaperExporter.exportProjectToGalleryWithRenderer(
                    context = app,
                    project = makeProject(pngFile),
                    params = EditParams(),
                    screenSize = SizeInt(240, 320),
                    maskBitmap = null,
                    format = ExportFormat.AUTO,
                    renderFn = renderStub
                )
            }
            val pngMeta = fileProvider.inserted[pngResult.uri]!!
            assertEquals("image/png", pngMeta.getAsString(MediaStore.Images.Media.MIME_TYPE))
            assertTrue(pngMeta.getAsString(MediaStore.Images.Media.DISPLAY_NAME).endsWith(".png"))
            val savedPng = fileProvider.backingFiles[pngResult.uri]!!.readBytes()
            assertTrue(
                "Expected PNG magic bytes",
                savedPng.size >= 8 &&
                    savedPng[0] == 0x89.toByte() &&
                    savedPng[1] == 0x50.toByte() &&
                    savedPng[2] == 0x4E.toByte() &&
                    savedPng[3] == 0x47.toByte()
            )

            val jpgResult = runBlocking {
                WallpaperExporter.exportProjectToGalleryWithRenderer(
                    context = app,
                    project = makeProject(jpgFile),
                    params = EditParams(),
                    screenSize = SizeInt(240, 320),
                    maskBitmap = null,
                    format = ExportFormat.AUTO,
                    renderFn = renderStub
                )
            }
            val jpgMeta = fileProvider.inserted[jpgResult.uri]!!
            assertEquals("image/jpeg", jpgMeta.getAsString(MediaStore.Images.Media.MIME_TYPE))
            assertTrue(jpgMeta.getAsString(MediaStore.Images.Media.DISPLAY_NAME).endsWith(".jpg"))
            val savedJpg = fileProvider.backingFiles[jpgResult.uri]!!.readBytes()
            assertTrue(
                "Expected JPEG magic bytes",
                savedJpg.size >= 3 &&
                    savedJpg[0] == 0xFF.toByte() &&
                    savedJpg[1] == 0xD8.toByte() &&
                    savedJpg[2] == 0xFF.toByte()
            )

            val webpResult = runBlocking {
                WallpaperExporter.exportProjectToGalleryWithRenderer(
                    context = app,
                    project = makeProject(webpFile),
                    params = EditParams(),
                    screenSize = SizeInt(240, 320),
                    maskBitmap = null,
                    format = ExportFormat.AUTO,
                    renderFn = renderStub
                )
            }
            val webpMeta = fileProvider.inserted[webpResult.uri]!!
            assertEquals("image/jpeg", webpMeta.getAsString(MediaStore.Images.Media.MIME_TYPE))
            assertTrue(webpMeta.getAsString(MediaStore.Images.Media.DISPLAY_NAME).endsWith(".jpg"))
            val savedWebpFallback = fileProvider.backingFiles[webpResult.uri]!!.readBytes()
            assertTrue(
                "Expected JPEG fallback magic bytes for WebP input",
                savedWebpFallback.size >= 3 &&
                    savedWebpFallback[0] == 0xFF.toByte() &&
                    savedWebpFallback[1] == 0xD8.toByte() &&
                    savedWebpFallback[2] == 0xFF.toByte()
            )
        } finally {
            pngFile.parentFile?.deleteRecursively()
            jpgFile.parentFile?.deleteRecursively()
            webpFile.parentFile?.deleteRecursively()
            fakeOut.deleteRecursively()
        }
    }

    @Test
    fun `settings screen shows Auto JPEG PNG without descriptions and persists selection`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = SettingsRepository(app)
        runBlocking { repo.setExportFormat(ExportFormat.AUTO) }
        val vm = SettingsViewModel(app)

        composeRule.setContent {
            VignetteWallTheme {
                SettingsScreen(onBack = {}, onOpenProject = {}, viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chip_format_auto").performScrollTo().assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("chip_format_jpeg").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_format_png").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("Auto").assertIsDisplayed()
        composeRule.onNodeWithText("JPEG").assertIsDisplayed()
        composeRule.onNodeWithText("PNG").assertIsDisplayed()
        composeRule.onNodeWithText("JPEG (95%)", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("PNG (Lossless)", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("95%", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Lossless", substring = true).assertDoesNotExist()

        composeRule.onNodeWithTag("chip_format_png").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.settings.value.exportFormat == ExportFormat.PNG
        }
        assertEquals(ExportFormat.PNG, runBlocking { repo.currentSettings().exportFormat })

        composeRule.onNodeWithTag("chip_format_jpeg").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.settings.value.exportFormat == ExportFormat.JPEG_95
        }
        assertEquals(ExportFormat.JPEG_95, runBlocking { repo.currentSettings().exportFormat })

        composeRule.onNodeWithTag("chip_format_auto").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.settings.value.exportFormat == ExportFormat.AUTO
        }
        assertEquals(ExportFormat.AUTO, runBlocking { repo.currentSettings().exportFormat })
    }
}
