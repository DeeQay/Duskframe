package com.example

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.ExportFormat
import com.example.data.LoadedProject
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.diagnostics.PerformanceTestRunner
import com.example.export.WallpaperExporter
import com.example.imaging.SyntheticPhotoGenerator
import com.example.math.ReferenceRenderer
import com.example.math.SizeInt
import com.example.model.AdjustParams
import com.example.model.AspectMode
import com.example.model.BlurParams
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.ProjectMeta
import com.example.model.SubjectParams
import com.example.model.VignetteParams
import com.example.model.VignetteShape
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.components.EditorTabActions
import com.example.ui.components.EditorTabBody
import com.example.vision.MlVisionPipeline
import com.example.vision.SubjectSegmentationBackend
import com.example.vision.SubjectStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FollowUpFixesRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class InMemoryMediaStoreProvider(private val backingDir: File) : ContentProvider() {
        private val nextId = AtomicLong(100L)
        val rows = ConcurrentHashMap<Long, File>()
        val isPendingById = ConcurrentHashMap<Long, Int>()

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val cols = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.IS_PENDING)
            val cursor = MatrixCursor(cols)
            rows.keys.sorted().forEach { id ->
                cursor.addRow(arrayOf<Any?>(id, isPendingById[id] ?: 1))
            }
            return cursor
        }

        override fun getType(uri: Uri): String = "image/jpeg"

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            backingDir.mkdirs()
            val id = nextId.incrementAndGet()
            val f = File(backingDir, "ms_$id.bin")
            f.createNewFile()
            rows[id] = f
            isPendingById[id] = values?.getAsInteger(MediaStore.Images.Media.IS_PENDING) ?: 1
            return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            val id = ContentUris.parseId(uri)
            val file = rows[id] ?: return null
            val pfdMode = ParcelFileDescriptor.parseMode(mode)
            return ParcelFileDescriptor.open(file, pfdMode)
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int {
            val id = ContentUris.parseId(uri)
            if (!rows.containsKey(id)) return 0
            values?.getAsInteger(MediaStore.Images.Media.IS_PENDING)?.let {
                isPendingById[id] = it
            }
            return 1
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            val id = ContentUris.parseId(uri)
            val f = rows.remove(id) ?: return 0
            isPendingById.remove(id)
            f.delete()
            return 1
        }
    }

    private fun testTabActions(): EditorTabActions = EditorTabActions(
        onCommitGesture = { _, _ -> },
        onSelectAspect = {},
        onToggleOrientation = {},
        onZoomLive = {},
        onStraightenLive = {},
        onRotate90 = {},
        onFlipHorizontal = {},
        onSmartFit = {},
        onCenterCrop = {},
        onStraightenDraggingChange = {},
        onToggleVignetteEnabled = {},
        onSelectVignetteShape = {},
        onVignetteStrengthLive = {},
        onVignetteSizeLive = {},
        onVignetteFeatherLive = {},
        onVignetteRoundnessLive = {},
        onVignetteStretchLive = {},
        onCenterVignette = {},
        onVignetteOnFace = {},
        onVignetteColorDiscrete = {},
        onVignetteColorLive = {},
        onBlurAmountLive = {},
        onBlurLinkedChange = {},
        onBlurSizeLive = {},
        onBlurFeatherLive = {},
        onSelectAdjustTarget = {},
        onBrightnessLive = { _, _ -> },
        onContrastLive = { _, _ -> },
        onShadowsLive = { _, _ -> },
        onHighlightsLive = { _, _ -> },
        onSaturationLive = { _, _ -> },
        onWarmthLive = { _, _ -> },
        onProtectVignetteChange = {},
        onProtectBlurChange = {},
        onVignetteProtectionLive = {},
        onBlurProtectionLive = {},
        onBgFillColorDiscrete = {},
        onBgFillColorLive = {},
        onEdgeShiftLive = {},
        onEdgeSoftnessLive = {},
        onEdgeCleanupLive = {},
        onShowMaskPressChange = {},
        onRetrySegmentation = {},
        onOpenMaskSettings = {},
        onApplyPreset = {},
        onApplyMyEdit = {},
        onRequestSavePreset = {},
        onRenamePreset = { _, _ -> },
        onDeletePreset = {},
        onSetDefaultLook = { _, _ -> }
    )

    @Test
    fun `every Look data class constructor default equals Look_NEUTRAL and Classic Oval is distinct constant`() {
        val defVig = VignetteParams()
        val defBlur = BlurParams()
        val defAdj = AdjustParams()
        val defSubj = SubjectParams()
        val defLook = Look()
        val defEdit = EditParams()

        assertEquals(0, defVig.strength)
        assertEquals(50, defVig.size)
        assertEquals(50, defVig.feather)
        assertEquals(0, defVig.roundness)
        assertEquals(0, defVig.stretch)
        assertEquals(0.50f, defVig.centerX, 1e-6f)
        assertEquals(0.50f, defVig.centerY, 1e-6f)
        assertEquals(0xFF000000L, defVig.colorArgb)
        assertEquals(VignetteShape.OVAL, defVig.shape)

        assertEquals(0, defBlur.amount)
        assertTrue(defBlur.linked)
        assertEquals(50, defBlur.size)
        assertEquals(50, defBlur.feather)

        listOf(defAdj.image, defAdj.subject, defAdj.background).forEach { tone ->
            assertEquals(0, tone.brightness)
            assertEquals(0, tone.contrast)
            assertEquals(0, tone.shadows)
            assertEquals(0, tone.highlights)
            assertEquals(0, tone.saturation)
            assertEquals(0, tone.warmth)
            assertTrue(tone.isNeutral())
        }
        assertTrue(defAdj.isNeutral())
        assertEquals(AdjustParams.NEUTRAL, defAdj)

        assertFalse(defSubj.protectVignette)
        assertTrue(defSubj.protectBlur)
        assertEquals(100, defSubj.vignetteProtection)
        assertEquals(100, defSubj.blurProtection)
        assertEquals(30, defSubj.edgeSoftness)
        assertNull(defSubj.bgFillColorArgb)
        assertEquals(0, defSubj.edgeShift)
        assertEquals(60, defSubj.edgeCleanup)

        assertEquals(Look.NEUTRAL, defLook)
        assertEquals(Look.NEUTRAL, defEdit.look)
        assertNotEquals(Look.NEUTRAL, Look.CLASSIC_OVAL)
        assertEquals(Look.CLASSIC_OVAL, BuiltInPresets.CLASSIC_OVAL.look)
        assertEquals(Look.NEUTRAL, BuiltInPresets.NONE.look)
    }

    @Test
    fun `None preset renders pixel-identical to source across 10 color patches`() {
        val (bmp, _) = SyntheticPhotoGenerator.generateColorPatchPhoto(stripeWidth = 20, height = 100)
        try {
            val buf = SyntheticPhotoGenerator.toArgbBuffer(bmp)
            val noneParams = EditParams(
                geometry = Geometry(aspectMode = AspectMode.ORIGINAL),
                look = BuiltInPresets.NONE.look
            )
            val out = ReferenceRenderer.render(
                outW = 200,
                outH = 100,
                source = buf,
                blurred = buf,
                mask = null,
                params = noneParams,
                applyDither = false
            )
            var maxDiff = 0
            for (i in buf.pixels.indices) {
                val a = buf.pixels[i]
                val b = out.pixels[i]
                maxDiff = max(
                    maxDiff,
                    max(
                        abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF)),
                        max(
                            abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF)),
                            abs((a and 0xFF) - (b and 0xFF))
                        )
                    )
                )
            }
            assertEquals("None preset must be a strict color identity (diff=$maxDiff)", 0, maxDiff)
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun `old params json without shadows or vignette loads as neutral and Default Look reset restores None`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = ProjectRepository(context)
        val settingsRepo = SettingsRepository(context)

        val src = SyntheticPhotoGenerator.generateFlatGrey(120, 160, 140)
        var projectId: String? = null
        try {
            val created = repo.createProjectFromBitmap(src, Look.CLASSIC_OVAL, BuiltInPresets.CLASSIC_OVAL.id)
            projectId = created.id

            // Simulate an older params.json missing shadows and other look keys
            val oldPartialJson = """
                {
                  "schemaVersion": 1,
                  "geometry": {"aspectMode": "RATIO_9_20", "zoom": 1.25},
                  "look": {
                    "vignette": {"strength": 35},
                    "adjust": {"brightness": 12}
                  }
                }
            """.trimIndent()
            File(created.folder, "params.json").writeText(oldPartialJson)

            val reloaded = repo.loadProject(created.id)
            assertNotNull(reloaded)
            val look = checkNotNull(reloaded).params.look
            assertEquals(0, look.adjust.image.shadows)
            assertEquals(12, look.adjust.image.brightness)
            assertEquals(35, look.vignette.strength)
            assertEquals(50, look.vignette.feather)
            assertEquals(0.50f, look.vignette.centerY, 1e-6f)
            assertEquals(Look.NEUTRAL.blur, look.blur)
            assertEquals(Look.NEUTRAL.subject, look.subject)

            // Default Look override & reset must restore Look.NEUTRAL ("None")
            settingsRepo.setDefaultLook("Custom Classic Oval", Look.CLASSIC_OVAL)
            assertEquals(Look.CLASSIC_OVAL, settingsRepo.currentSettings().defaultLook)
            settingsRepo.resetDefaultLookToNone()
            val afterReset = settingsRepo.currentSettings()
            assertEquals("None", afterReset.defaultLookName)
            assertEquals(Look.NEUTRAL, afterReset.defaultLook)
        } finally {
            src.recycle()
            projectId?.let { repo.deleteProject(it) }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `hanging Subject installer times out at 10s uses Selfie fallback then switches to Subject on next project`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(10_000L, MlVisionPipeline.SUBJECT_MODULE_WAIT_TIMEOUT_MS)

        val (bmp, mask) = SyntheticPhotoGenerator.generateDiscAndMask(96, 128, discRadiusPx = 30f)
        val w = bmp.width
        val h = bmp.height
        val fullConf = FloatArray(w * h) { idx ->
            val x = idx % w - w / 2
            val y = idx / w - h / 2
            if (x * x + y * y <= 24 * 24) 0.95f else 0.05f
        }

        val neverCompletingInstall = CompletableDeferred<Boolean>()
        var moduleReady = false
        var subjectModelCalls = 0
        var selfieModelCalls = 0

        val fakeBackend = object : SubjectSegmentationBackend {
            override suspend fun isSubjectModuleAvailable(context: Context): Boolean? = moduleReady
            override suspend fun installSubjectModuleAndAwait(context: Context): Boolean {
                // Deliberately hangs forever to verify 10s bound
                return neverCompletingInstall.await()
            }

            override suspend fun runSubjectSegmentation(context: Context, bitmap: Bitmap): Triple<FloatArray, Int, Int>? {
                subjectModelCalls++
                return Triple(fullConf, w, h)
            }

            override suspend fun runSelfieSegmentation(bitmap: Bitmap): Triple<FloatArray, Int, Int>? {
                selfieModelCalls++
                return Triple(fullConf, w, h)
            }
        }

        try {
            val statuses1 = mutableListOf<SubjectStatus>()
            val tStart = currentTime
            val firstResult = MlVisionPipeline.segmentSubjectWithBackend(
                context = context,
                bitmap = bmp,
                backend = fakeBackend,
                onStatusChange = { statuses1 += it }
            )
            val elapsedVirtualMs = currentTime - tStart

            assertEquals("Timeout wait must be strictly bounded at 10s", 10_000L, elapsedVirtualMs)
            assertTrue("Status sequence must reflect DOWNLOADING_MODEL before timeout", SubjectStatus.DOWNLOADING_MODEL in statuses1)
            assertEquals(SubjectStatus.FOUND, firstResult.status)
            assertTrue("Must fall back to Selfie Segmentation after 10s wait", firstResult.usedFallback)
            assertEquals(1, selfieModelCalls)
            assertEquals(0, subjectModelCalls)

            // Play Services finishes in background before the next project opens
            moduleReady = true
            val statuses2 = mutableListOf<SubjectStatus>()
            val secondResult = MlVisionPipeline.segmentSubjectWithBackend(
                context = context,
                bitmap = bmp,
                backend = fakeBackend,
                onStatusChange = { statuses2 += it }
            )
            assertEquals(SubjectStatus.FOUND, secondResult.status)
            assertFalse("Next project must use Subject model once installed", secondResult.usedFallback)
            assertEquals(1, subjectModelCalls)
            assertEquals(1, selfieModelCalls)
            assertFalse(SubjectStatus.DOWNLOADING_MODEL in statuses2)
        } finally {
            bmp.recycle()
            mask.recycle()
        }
    }

    @Test
    fun `Subject tab never blocks user navigation or tab switching while model is downloading`() {
        var currentTab by mutableStateOf(EditorTab.SUBJECT)
        composeRule.setContent {
            val actions = remember { testTabActions() }
            val state = EditorScreenState.Ready(
                projectId = "p_dl",
                sourceWidth = 1080,
                sourceHeight = 2424,
                screenSize = SizeInt(1080, 2424),
                params = EditParams(look = Look.CLASSIC_OVAL),
                lastAppliedPresetLook = Look.CLASSIC_OVAL,
                activePresetId = BuiltInPresets.CLASSIC_OVAL.id,
                canUndo = false,
                canRedo = false,
                hapticsEnabled = false,
                smartCropEnabled = true,
                exportFormat = ExportFormat.JPEG_95,
                faceBoxes = emptyList(),
                subjectCentroid = null,
                subjectStatus = SubjectStatus.DOWNLOADING_MODEL,
                hasSubjectMask = false,
                activeTab = currentTab,
                presets = BuiltInPresets.ALL
            )
            Column {
                Button(
                    onClick = { currentTab = EditorTab.VIGNETTE },
                    modifier = Modifier.testTag("switch_to_vignette_btn")
                ) {
                    Text("Go Vignette")
                }
                EditorTabBody(state = state, actions = actions)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("subject_status_text").assertIsDisplayed()
        // Switching away from Subject tab while DOWNLOADING_MODEL completes immediately without blocking
        composeRule.onNodeWithTag("switch_to_vignette_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(EditorTab.VIGNETTE, currentTab)
        composeRule.onNodeWithTag("slider_vig_strength").assertIsDisplayed()
    }

    @Test
    fun `15b full export measures decode render encode MediaStore write and cleans up MediaStore row`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val msBackingDir = File(context.cacheDir, "fake_mediastore")
        val provider = InMemoryMediaStoreProvider(msBackingDir).apply {
            attachInfo(
                context,
                android.content.pm.ProviderInfo().apply {
                    authority = MediaStore.AUTHORITY
                    exported = true
                }
            )
        }
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)

        val softwareRender: suspend (
            Int, Int, Bitmap, Bitmap?, Bitmap?, Bitmap?, EditParams, com.example.math.Mat3, com.example.math.Mat3, Boolean
        ) -> Bitmap = { outW, outH, srcBmp, blurBmp, maskBmp, bgBmp, params, _, _, dither ->
            val srcBuf = SyntheticPhotoGenerator.toArgbBuffer(srcBmp)
            val blurBuf = blurBmp?.let { SyntheticPhotoGenerator.toArgbBuffer(it) } ?: srcBuf
            val maskBuf = maskBmp?.let { SyntheticPhotoGenerator.toArgbBuffer(it) }
            val bgBuf = bgBmp?.let { SyntheticPhotoGenerator.toArgbBuffer(it) }
            val outBuf = ReferenceRenderer.render(
                outW = outW,
                outH = outH,
                source = srcBuf,
                blurred = blurBuf,
                mask = maskBuf,
                params = params,
                applyDither = dither,
                bgEst = bgBuf
            )
            Bitmap.createBitmap(outBuf.pixels, outW, outH, Bitmap.Config.ARGB_8888)
        }

        val tmpFile = File(context.cacheDir, "test_full_export_src.jpg")
        val bmp = SyntheticPhotoGenerator.generateTestPhoto(400, 600)
        var createdUri: Uri? = null
        try {
            FileOutputStream(tmpFile).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            val proj = LoadedProject(
                id = "full_exp",
                folder = context.cacheDir,
                sourceFile = tmpFile,
                maskFile = File(context.cacheDir, "m.png"),
                thumbFile = File(context.cacheDir, "t.jpg"),
                params = EditParams(look = BuiltInPresets.CLASSIC_OVAL.look),
                meta = ProjectMeta(id = "full_exp", createdAt = 0L, updatedAt = 0L, sourceWidth = 400, sourceHeight = 600)
            )
            val res = WallpaperExporter.exportProjectToGalleryWithRenderer(
                context = context,
                project = proj,
                params = proj.params,
                screenSize = SizeInt(270, 600),
                maskBitmap = null,
                format = ExportFormat.JPEG_95,
                ditherEnabled = true,
                renderFn = softwareRender
            )
            createdUri = res.uri
            assertTrue("Expected positive encoded byteCount, got ${res.byteCount}", res.byteCount > 1000L)
            assertEquals(270, res.outputWidth)
            assertEquals(600, res.outputHeight)
            assertEquals(
                res.timings.totalMs,
                res.timings.decodeMs + res.timings.renderMs + res.timings.encodeMs + res.timings.mediaStoreWriteMs
            )

            // Verify written MediaStore file is valid JPEG of expected size & marked not-pending (IS_PENDING = 0)
            assertEquals(1, provider.rows.size)
            val id = provider.rows.keys.first()
            assertEquals(0, provider.isPendingById[id])
            val decoded = context.contentResolver.openInputStream(res.uri)?.use { BitmapFactory.decodeStream(it) }
            assertNotNull("Expected valid image stream written to MediaStore", decoded)
            assertEquals(270, checkNotNull(decoded).width)
            assertEquals(600, decoded.height)
            decoded.recycle()

            context.contentResolver.delete(res.uri, null, null)
            createdUri = null
            assertEquals(0, provider.rows.size)

            // Run PerformanceTestRunner.runExport12MpPerf directly and verify all 4 stage times + cleanup
            val check = PerformanceTestRunner.runExport12MpPerf(
                context = context,
                screenSize = SizeInt(270, 600),
                emulator = false,
                renderFn = softwareRender
            )
            assertTrue("15b full export check failed: ${check.detail}", check.passed)
            assertTrue("Missing decode= in detail: ${check.detail}", check.detail.contains("decode="))
            assertTrue("Missing render= in detail: ${check.detail}", check.detail.contains("render="))
            assertTrue("Missing encode= in detail: ${check.detail}", check.detail.contains("encode="))
            assertTrue("Missing mediaStore= in detail: ${check.detail}", check.detail.contains("mediaStore="))
            assertTrue("Missing Total= in detail: ${check.detail}", check.detail.contains("Total="))
            assertEquals("Synthetic 15b MediaStore entry must be cleaned up after run", 0, provider.rows.size)
        } finally {
            createdUri?.let { runCatching { context.contentResolver.delete(it, null, null) } }
            bmp.recycle()
            tmpFile.delete()
            msBackingDir.deleteRecursively()
        }
    }
}
