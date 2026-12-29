package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.ProjectRepository
import com.example.imaging.ScreenMetrics
import com.example.imaging.SyntheticPhotoGenerator
import com.example.math.GeometryMath
import com.example.math.SmartCropMath
import com.example.math.UndoHistory
import com.example.math.Vec2
import com.example.model.AdjustTarget
import com.example.model.AspectMode
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Look
import com.example.model.NormalizedPoint
import com.example.model.NormalizedRect
import com.example.model.VignetteShape
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.EditorViewModel
import com.example.ui.screens.EditorScreen
import com.example.ui.theme.VignetteWallTheme
import com.example.vision.MaskRefiner
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3ModelAndUiRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun cleanupProjects() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val repo = ProjectRepository(context)
            repo.deleteAllProjects()
            repo.loadUserPresets().forEach { repo.deleteUserPreset(it.id) }
        }
    }

    private fun createSeededProject(app: Application): com.example.data.LoadedProject = runBlocking {
        val repo = ProjectRepository(app)
        repo.deleteAllProjects()
        val (srcBmp, maskBmp) = SyntheticPhotoGenerator.generateDiscAndMask(300, 400, discRadiusPx = 70f)
        val created = repo.createProjectFromBitmap(srcBmp, Look.CLASSIC_OVAL, BuiltInPresets.CLASSIC_OVAL.id)
        srcBmp.recycle()

        val conf = MaskRefiner.confidenceFromGrayscaleBitmap(maskBmp)
        val rawConfBmp = MaskRefiner.confidenceToGrayscaleBitmap(conf, maskBmp.width, maskBmp.height)
        FileOutputStream(File(created.folder, "mask_raw.png")).use {
            rawConfBmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        rawConfBmp.recycle()
        maskBmp.recycle()

        val faceBoxes = listOf(NormalizedRect(0.35f, 0.25f, 0.65f, 0.50f))
        val updatedMeta = created.meta.copy(
            maskAttempted = true,
            hasMask = true,
            faceBoxes = faceBoxes,
            subjectCentroid = NormalizedPoint(0.50f, 0.45f)
        )
        repo.saveMeta(created.id, updatedMeta)
        repo.loadProject(created.id)!!
    }

    private fun waitForEditorReady(vm: EditorViewModel): EditorScreenState.Ready {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            val cur = vm.screenState.value
            if (cur is EditorScreenState.Error) {
                throw AssertionError("EditorViewModel error: ${cur.message}")
            }
            cur is EditorScreenState.Ready
        }
        return vm.screenState.value as EditorScreenState.Ready
    }

    @Test
    fun `model-based 3000 random operations across all controls keep ViewModel and reference model identical`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val loaded = createSeededProject(app)
        val store = ViewModelStore()
        try {
            val vm = ViewModelProvider(
                store,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                        return EditorViewModel(app, SavedStateHandle(mapOf("projectId" to loaded.id))) as T
                    }
                }
            ).get("phase3_model", EditorViewModel::class.java)

            withTimeout(10_000L) {
                while (vm.screenState.value !is EditorScreenState.Ready) {
                    shadowOf(Looper.getMainLooper()).idle()
                    kotlinx.coroutines.delay(10L)
                }
            }

            val initial = vm.screenState.value as EditorScreenState.Ready
            val screenSize = ScreenMetrics.getPortraitScreenSize(app)
            val srcW = initial.sourceWidth
            val srcH = initial.sourceHeight
            val faceBoxes = initial.faceBoxes
            val centroid = initial.subjectCentroid
            val swatches = listOf(0xFF000000L, 0xFFFFFFFFL, 0xFF336699L, 0xFF994422L)

            fun constrain(p: EditParams): EditParams {
                val outSize = GeometryMath.outputSizeForAspect(
                    p.geometry.aspectMode, screenSize.width, screenSize.height,
                    srcW, srcH, p.geometry.rotation90, p.geometry.isLandscape
                )
                return p.copy(
                    geometry = GeometryMath.constrain(
                        p.geometry, srcW, srcH, outSize.width, outSize.height
                    )
                )
            }

            // Minimal reference model
            var refParams = initial.params
            var refTab = initial.activeTab
            var refUserTouchedGeometry = initial.params.geometry.panX != 0f ||
                initial.params.geometry.panY != 0f ||
                initial.params.geometry.zoom != 1f ||
                initial.params.geometry.rotation90 != 0 ||
                initial.params.geometry.straighten != 0f ||
                initial.params.geometry.flipH
            val refHistory = UndoHistory(refParams, maxStates = 100)

            fun refLive(isLookEdit: Boolean = true, transform: (EditParams) -> EditParams) {
                val raw = transform(refParams)
                val withMy = if (isLookEdit && raw.look != refParams.look) raw.copy(myEditLook = raw.look) else raw
                refParams = constrain(withMy)
            }

            fun refCommit(coalesceKey: String?) {
                refHistory.push(refParams, coalesceKey)
            }

            fun refDiscrete(isLookEdit: Boolean = true, coalesceKey: String? = null, transform: (EditParams) -> EditParams) {
                val raw = transform(refParams)
                val withMy = if (isLookEdit && raw.look != refParams.look) raw.copy(myEditLook = raw.look) else raw
                refParams = constrain(withMy)
                refHistory.push(refParams, coalesceKey)
            }

            val rng = Random(30002026)
            val tabs = EditorTab.entries.toTypedArray()
            val aspects = AspectMode.entries.toTypedArray()

            val targets = AdjustTarget.entries.toTypedArray()

            for (step in 0 until 3000) {
                val op = rng.nextInt(39)
                when (op) {
                    // Tab switch
                    0 -> {
                        val t = tabs[rng.nextInt(tabs.size)]
                        vm.selectTab(t)
                        refTab = t
                    }
                    // Adjust sliders across all 3 targets (verifies target isolation: changing one target never alters another)
                    1 -> {
                        val target = targets[rng.nextInt(targets.size)]
                        val v = rng.nextInt(-100, 101)
                        val prevAdj = refParams.look.adjust
                        vm.setBrightnessLive(v, target)
                        refLive { it.withLook(it.look.copy(adjust = it.look.adjust.updateTarget(target) { t -> t.copy(brightness = v) })) }
                        targets.filter { it != target }.forEach { other ->
                            assertEquals(prevAdj.forTarget(other), (vm.screenState.value as EditorScreenState.Ready).params.look.adjust.forTarget(other))
                        }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("adj_brightness_${target.name}", false)
                            refCommit("adj_brightness_${target.name}")
                        }
                    }
                    2 -> {
                        val target = targets[rng.nextInt(targets.size)]
                        val v = rng.nextInt(-100, 101)
                        val prevAdj = refParams.look.adjust
                        vm.setContrastLive(v, target)
                        refLive { it.withLook(it.look.copy(adjust = it.look.adjust.updateTarget(target) { t -> t.copy(contrast = v) })) }
                        targets.filter { it != target }.forEach { other ->
                            assertEquals(prevAdj.forTarget(other), (vm.screenState.value as EditorScreenState.Ready).params.look.adjust.forTarget(other))
                        }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("adj_contrast_${target.name}", false)
                            refCommit("adj_contrast_${target.name}")
                        }
                    }
                    3 -> {
                        val target = targets[rng.nextInt(targets.size)]
                        val v = rng.nextInt(-100, 101)
                        val prevAdj = refParams.look.adjust
                        vm.setShadowsLive(v, target)
                        refLive { it.withLook(it.look.copy(adjust = it.look.adjust.updateTarget(target) { t -> t.copy(shadows = v) })) }
                        targets.filter { it != target }.forEach { other ->
                            assertEquals(prevAdj.forTarget(other), (vm.screenState.value as EditorScreenState.Ready).params.look.adjust.forTarget(other))
                        }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("adj_shadows_${target.name}", false)
                            refCommit("adj_shadows_${target.name}")
                        }
                    }
                    4 -> {
                        val target = targets[rng.nextInt(targets.size)]
                        val v = rng.nextInt(-100, 101)
                        val prevAdj = refParams.look.adjust
                        vm.setHighlightsLive(v, target)
                        refLive { it.withLook(it.look.copy(adjust = it.look.adjust.updateTarget(target) { t -> t.copy(highlights = v) })) }
                        targets.filter { it != target }.forEach { other ->
                            assertEquals(prevAdj.forTarget(other), (vm.screenState.value as EditorScreenState.Ready).params.look.adjust.forTarget(other))
                        }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("adj_highlights_${target.name}", false)
                            refCommit("adj_highlights_${target.name}")
                        }
                    }
                    5 -> {
                        val target = targets[rng.nextInt(targets.size)]
                        val v = rng.nextInt(-100, 101)
                        val prevAdj = refParams.look.adjust
                        vm.setSaturationLive(v, target)
                        refLive { it.withLook(it.look.copy(adjust = it.look.adjust.updateTarget(target) { t -> t.copy(saturation = v) })) }
                        targets.filter { it != target }.forEach { other ->
                            assertEquals(prevAdj.forTarget(other), (vm.screenState.value as EditorScreenState.Ready).params.look.adjust.forTarget(other))
                        }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("adj_saturation_${target.name}", false)
                            refCommit("adj_saturation_${target.name}")
                        }
                    }
                    6 -> {
                        val target = targets[rng.nextInt(targets.size)]
                        val v = rng.nextInt(-100, 101)
                        val prevAdj = refParams.look.adjust
                        vm.setWarmthLive(v, target)
                        refLive { it.withLook(it.look.copy(adjust = it.look.adjust.updateTarget(target) { t -> t.copy(warmth = v) })) }
                        targets.filter { it != target }.forEach { other ->
                            assertEquals(prevAdj.forTarget(other), (vm.screenState.value as EditorScreenState.Ready).params.look.adjust.forTarget(other))
                        }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("adj_warmth_${target.name}", false)
                            refCommit("adj_warmth_${target.name}")
                        }
                    }
                    // Blur controls
                    7 -> {
                        val v = rng.nextInt(0, 101)
                        vm.setBlurAmountLive(v)
                        refLive { it.withLook(it.look.copy(blur = it.look.blur.copy(amount = v))) }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("blur_amount", false)
                            refCommit("blur_amount")
                        }
                    }
                    8 -> {
                        val linked = rng.nextBoolean()
                        vm.setBlurLinked(linked)
                        refDiscrete { it.withLook(it.look.copy(blur = it.look.blur.copy(linked = linked))) }
                    }
                    9 -> {
                        val v = rng.nextInt(0, 101)
                        vm.setBlurSizeLive(v)
                        refLive { it.withLook(it.look.copy(blur = it.look.blur.copy(size = v))) }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("blur_size", false)
                            refCommit("blur_size")
                        }
                    }
                    10 -> {
                        val v = rng.nextInt(0, 101)
                        vm.setBlurFeatherLive(v)
                        refLive { it.withLook(it.look.copy(blur = it.look.blur.copy(feather = v))) }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("blur_feather", false)
                            refCommit("blur_feather")
                        }
                    }
                    // Vignette controls + color
                    11 -> {
                        vm.toggleVignetteEnabled()
                        refDiscrete { it.withLook(it.look.copy(vignette = it.look.vignette.copy(enabled = !it.look.vignette.enabled))) }
                    }
                    12 -> {
                        val s = if (rng.nextBoolean()) VignetteShape.OVAL else VignetteShape.CIRCLE
                        vm.setVignetteShape(s)
                        refDiscrete { it.withLook(it.look.copy(vignette = it.look.vignette.copy(shape = s))) }
                    }
                    13 -> {
                        val v = rng.nextInt(0, 101)
                        vm.setVignetteStrengthLive(v)
                        refLive { it.withLook(it.look.copy(vignette = it.look.vignette.copy(strength = v))) }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("vig_strength", false)
                            refCommit("vig_strength")
                        }
                    }
                    14 -> {
                        val v = rng.nextInt(0, 101)
                        vm.setVignetteSizeLive(v)
                        refLive { it.withLook(it.look.copy(vignette = it.look.vignette.copy(size = v))) }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("vig_size", false)
                            refCommit("vig_size")
                        }
                    }
                    15 -> {
                        val v = rng.nextInt(0, 101)
                        vm.setVignetteFeatherLive(v)
                        refLive { it.withLook(it.look.copy(vignette = it.look.vignette.copy(feather = v))) }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("vig_feather", false)
                            refCommit("vig_feather")
                        }
                    }
                    16 -> {
                        val v = rng.nextInt(0, 101)
                        vm.setVignetteRoundnessLive(v)
                        refLive { it.withLook(it.look.copy(vignette = it.look.vignette.copy(roundness = v))) }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("vig_roundness", false)
                            refCommit("vig_roundness")
                        }
                    }
                    17 -> {
                        val v = rng.nextInt(-100, 101)
                        vm.setVignetteStretchLive(v)
                        refLive { it.withLook(it.look.copy(vignette = it.look.vignette.copy(stretch = v))) }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("vig_stretch", false)
                            refCommit("vig_stretch")
                        }
                    }
                    18 -> {
                        vm.centerVignette()
                        refDiscrete { it.withLook(it.look.copy(vignette = it.look.vignette.copy(centerX = 0.50f, centerY = 0.50f))) }
                    }
                    19 -> {
                        val c = swatches[rng.nextInt(swatches.size)]
                        vm.setVignetteColorDiscrete(c)
                        refDiscrete { it.withLook(it.look.copy(vignette = it.look.vignette.copy(colorArgb = c))) }
                    }
                    20 -> {
                        val c = 0xFF000000L or rng.nextInt(0, 0x1000000).toLong()
                        vm.setVignetteColorLive(c)
                        refLive { it.withLook(it.look.copy(vignette = it.look.vignette.copy(colorArgb = c))) }
                        vm.commitGesture("vig_color", false)
                        refCommit("vig_color")
                    }
                    // Preview vignette/blur gesture delta
                    21 -> {
                        val dx = (rng.nextFloat() - 0.5f) * 0.2f
                        val dy = (rng.nextFloat() - 0.5f) * 0.2f
                        val ds = rng.nextInt(-10, 11)
                        val useBlur = rng.nextBoolean()
                        vm.applyVignetteBlurGestureDeltaLive(dx, dy, ds, useBlur)
                        refLive { p ->
                            var lk = p.look
                            if (abs(dx) > 1e-6f || abs(dy) > 1e-6f) {
                                lk = lk.copy(
                                    vignette = lk.vignette.copy(
                                        centerX = (lk.vignette.centerX + dx).coerceIn(0f, 1f),
                                        centerY = (lk.vignette.centerY + dy).coerceIn(0f, 1f)
                                    )
                                )
                            }
                            if (ds != 0) {
                                lk = if (useBlur && !lk.blur.linked) {
                                    lk.copy(blur = lk.blur.copy(size = (lk.blur.size + ds).coerceIn(0, 100)))
                                } else {
                                    lk.copy(vignette = lk.vignette.copy(size = (lk.vignette.size + ds).coerceIn(0, 100)))
                                }
                            }
                            p.withLook(lk)
                        }
                        vm.commitGesture("vignette_preview_drag", false)
                        refCommit("vignette_preview_drag")
                    }
                    // Crop controls
                    22 -> {
                        val m = aspects[rng.nextInt(aspects.size)]
                        vm.setAspectMode(m)
                        refDiscrete { p ->
                            val outSize = GeometryMath.outputSizeForAspect(
                                m, screenSize.width, screenSize.height,
                                srcW, srcH, p.geometry.rotation90, p.geometry.isLandscape
                            )
                            val nextG = if (!refUserTouchedGeometry && initial.smartCropEnabled) {
                                SmartCropMath.computeSmartCrop(
                                    srcW, srcH, outSize.width, outSize.height,
                                    m, p.geometry.isLandscape, p.geometry.rotation90, p.geometry.flipH,
                                    faceBoxes, centroid
                                )
                            } else {
                                GeometryMath.constrain(
                                    p.geometry.copy(aspectMode = m),
                                    srcW, srcH, outSize.width, outSize.height
                                )
                            }
                            p.withGeometry(nextG)
                        }
                    }
                    23 -> {
                        val z = 1f + rng.nextInt(0, 140) * 0.05f
                        vm.setZoomLive(z)
                        refUserTouchedGeometry = true
                        refLive { it.withGeometry(it.geometry.copy(zoom = z)) }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("slider_zoom", true)
                            refCommit("slider_zoom")
                        }
                    }
                    24 -> {
                        val a = rng.nextInt(-450, 451) * 0.1f
                        vm.setStraightenLive(a)
                        refUserTouchedGeometry = true
                        refLive { it.withGeometry(it.geometry.copy(straighten = a)) }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("slider_straighten", true)
                            refCommit("slider_straighten")
                        }
                    }
                    25 -> {
                        vm.rotate90CW()
                        refUserTouchedGeometry = true
                        refDiscrete { p ->
                            val outSize = GeometryMath.outputSizeForAspect(
                                p.geometry.aspectMode, screenSize.width, screenSize.height,
                                srcW, srcH, p.geometry.rotation90, p.geometry.isLandscape
                            )
                            p.withGeometry(GeometryMath.rotate90CW(p.geometry, srcW, srcH, outSize.width, outSize.height))
                        }
                    }
                    26 -> {
                        vm.flipHorizontal()
                        refUserTouchedGeometry = true
                        refDiscrete { p ->
                            val outSize = GeometryMath.outputSizeForAspect(
                                p.geometry.aspectMode, screenSize.width, screenSize.height,
                                srcW, srcH, p.geometry.rotation90, p.geometry.isLandscape
                            )
                            p.withGeometry(GeometryMath.flipHorizontal(p.geometry, srcW, srcH, outSize.width, outSize.height))
                        }
                    }
                    27 -> {
                        vm.centerCrop()
                        refUserTouchedGeometry = true
                        refDiscrete { p -> p.withGeometry(p.geometry.copy(panX = 0f, panY = 0f)) }
                    }
                    28 -> {
                        vm.applySmartFit()
                        refUserTouchedGeometry = false
                        refDiscrete { p ->
                            val outSize = GeometryMath.outputSizeForAspect(
                                p.geometry.aspectMode, screenSize.width, screenSize.height,
                                srcW, srcH, p.geometry.rotation90, p.geometry.isLandscape
                            )
                            p.withGeometry(
                                SmartCropMath.computeSmartCrop(
                                    srcW, srcH, outSize.width, outSize.height,
                                    p.geometry.aspectMode, p.geometry.isLandscape,
                                    p.geometry.rotation90, p.geometry.flipH,
                                    faceBoxes, centroid
                                )
                            )
                        }
                    }
                    // Subject / Background / Edge controls
                    29 -> {
                        val b = rng.nextBoolean()
                        vm.setProtectVignette(b)
                        refDiscrete { it.withLook(it.look.copy(subject = it.look.subject.copy(protectVignette = b))) }
                    }
                    30 -> {
                        val b = rng.nextBoolean()
                        vm.setProtectBlur(b)
                        refDiscrete { it.withLook(it.look.copy(subject = it.look.subject.copy(protectBlur = b))) }
                    }
                    31 -> {
                        val v = rng.nextInt(0, 101)
                        vm.setVignetteProtectionLive(v)
                        refLive { it.withLook(it.look.copy(subject = it.look.subject.copy(vignetteProtection = v))) }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("subj_vig_protection", false)
                            refCommit("subj_vig_protection")
                        }
                    }
                    32 -> {
                        val v = rng.nextInt(0, 101)
                        vm.setBlurProtectionLive(v)
                        refLive { it.withLook(it.look.copy(subject = it.look.subject.copy(blurProtection = v))) }
                        if (rng.nextBoolean()) {
                            vm.commitGesture("subj_blur_protection", false)
                            refCommit("subj_blur_protection")
                        }
                    }
                    33 -> {
                        val c: Long? = if (rng.nextBoolean()) null else swatches[rng.nextInt(swatches.size)]
                        vm.setBgFillColorDiscrete(c)
                        refDiscrete { it.withLook(it.look.copy(subject = it.look.subject.copy(bgFillColorArgb = c))) }
                    }
                    34 -> {
                        val shift = rng.nextInt(-100, 101)
                        val soft = rng.nextInt(0, 101)
                        val clean = rng.nextInt(0, 101)
                        vm.setEdgeShiftLive(shift)
                        refLive { it.withLook(it.look.copy(subject = it.look.subject.copy(edgeShift = shift))) }
                        vm.setEdgeSoftnessLive(soft)
                        refLive { it.withLook(it.look.copy(subject = it.look.subject.copy(edgeSoftness = soft))) }
                        vm.setEdgeCleanupLive(clean)
                        refLive { it.withLook(it.look.copy(subject = it.look.subject.copy(edgeCleanup = clean))) }
                        vm.commitGesture("subj_edge_mix", false)
                        refCommit("subj_edge_mix")
                    }
                    // Preset tap
                    35 -> {
                        val preset = BuiltInPresets.ALL[rng.nextInt(BuiltInPresets.ALL.size)]
                        vm.applyPreset(preset)
                        refParams = refParams.withLook(preset.look)
                        refHistory.push(refParams)
                    }
                    // My edit tap
                    36 -> {
                        vm.applyMyEdit()
                        val saved = refParams.myEditLook
                        if (saved != null) {
                            refParams = refParams.withLook(saved)
                            refHistory.push(refParams)
                        }
                    }
                    // Undo
                    37 -> {
                        vm.undo()
                        val undone = refHistory.undo()
                        if (undone != null) refParams = undone.copy(myEditLook = refParams.myEditLook)
                    }
                    // Redo
                    else -> {
                        vm.redo()
                        val redone = refHistory.redo()
                        if (redone != null) refParams = redone.copy(myEditLook = refParams.myEditLook)
                    }
                }

                if (step % 50 == 0) {
                    shadowOf(Looper.getMainLooper()).idle()
                }
                val actual = vm.screenState.value as EditorScreenState.Ready
                assertEquals("Step $step (op=$op): activeTab mismatch", refTab, actual.activeTab)
                assertEquals("Step $step (op=$op): EditParams mismatch", refParams, actual.params)
                assertEquals("Step $step (op=$op): canUndo mismatch", refHistory.canUndo, actual.canUndo)
                assertEquals("Step $step (op=$op): canRedo mismatch", refHistory.canRedo, actual.canRedo)
            }

            shadowOf(Looper.getMainLooper()).idle()
            withTimeout(15_000L) {
                vm.awaitBlurAndMaskIdle()
            }
        } finally {
            store.clear()
        }
    }

    @Test
    fun `compose UI Adjust sliders keep distinct values and Blur Amount keeps Linked switch state`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val loaded = createSeededProject(app)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to loaded.id)))

        composeRule.setContent {
            VignetteWallTheme(forceDark = true) {
                EditorScreen(onBack = {}, viewModel = vm)
            }
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        // 1) Adjust tab: drag all 6 Adjust sliders sequentially and assert none reset each other
        composeRule.onNodeWithTag("tab_adjust").performClick()
        composeRule.waitForIdle()

        val adjustTags = listOf(
            "slider_adj_brightness",
            "slider_adj_contrast",
            "slider_adj_shadows",
            "slider_adj_highlights",
            "slider_adj_saturation",
            "slider_adj_warmth"
        )
        adjustTags.forEachIndexed { idx, tag ->
            composeRule.onNodeWithTag(tag).performScrollTo()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(tag).performTouchInput {
                // Drag across distinct positions on the track so every slider moves to a non-default value
                val startX = centerX
                val targetX = if (idx % 2 == 0) right - 20f - idx * 8f else left + 20f + idx * 8f
                down(Offset(startX, centerY))
                moveTo(Offset(targetX, centerY))
                up()
            }
            composeRule.waitForIdle()
        }

        val afterAllAdjust = (vm.screenState.value as EditorScreenState.Ready).params.look.adjust.image
        assertTrue("Brightness should be positive, was ${afterAllAdjust.brightness}", afterAllAdjust.brightness > 20)
        assertTrue("Contrast should be negative, was ${afterAllAdjust.contrast}", afterAllAdjust.contrast < -20)
        assertTrue("Shadows should be positive, was ${afterAllAdjust.shadows}", afterAllAdjust.shadows > 20)
        assertTrue("Highlights should be negative, was ${afterAllAdjust.highlights}", afterAllAdjust.highlights < -20)
        assertTrue("Saturation should be positive, was ${afterAllAdjust.saturation}", afterAllAdjust.saturation > 20)
        assertTrue("Warmth should be negative, was ${afterAllAdjust.warmth}", afterAllAdjust.warmth < -20)

        // Drag Shadows again (the exact second symptom from user bug report) and verify Highlights + Brightness + Contrast stay intact
        composeRule.onNodeWithTag("slider_adj_shadows").performScrollTo()
        composeRule.onNodeWithTag("slider_adj_shadows").performTouchInput {
            swipeLeft()
        }
        composeRule.waitForIdle()
        val afterShadowsRedrag = (vm.screenState.value as EditorScreenState.Ready).params.look.adjust.image
        assertEquals(afterAllAdjust.brightness, afterShadowsRedrag.brightness)
        assertEquals(afterAllAdjust.contrast, afterShadowsRedrag.contrast)
        assertEquals(afterAllAdjust.highlights, afterShadowsRedrag.highlights)
        assertEquals(afterAllAdjust.saturation, afterShadowsRedrag.saturation)
        assertEquals(afterAllAdjust.warmth, afterShadowsRedrag.warmth)

        // 2) Blur tab: turn Linked OFF, move Amount -> Linked stays OFF
        composeRule.onNodeWithTag("tab_blur").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("switch_blur_linked").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse((vm.screenState.value as EditorScreenState.Ready).params.look.blur.linked)

        composeRule.onNodeWithTag("slider_blur_amount").performScrollTo().performTouchInput {
            swipeRight()
        }
        composeRule.waitForIdle()
        val afterBlurUnlinked = (vm.screenState.value as EditorScreenState.Ready).params.look.blur
        assertFalse("Linked must stay OFF after dragging Blur Amount", afterBlurUnlinked.linked)
        assertTrue("Blur amount should increase after drag", afterBlurUnlinked.amount > 0)

        // Turn Linked ON, move Amount -> Linked stays ON
        composeRule.onNodeWithTag("switch_blur_linked").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue((vm.screenState.value as EditorScreenState.Ready).params.look.blur.linked)

        composeRule.onNodeWithTag("slider_blur_amount").performScrollTo().performTouchInput {
            down(Offset(centerX, centerY))
            moveTo(Offset(left + 30f, centerY))
            up()
        }
        composeRule.waitForIdle()
        val afterBlurRelinked = (vm.screenState.value as EditorScreenState.Ready).params.look.blur
        assertTrue("Linked must stay ON after dragging Blur Amount", afterBlurRelinked.linked)

        // 3) Vignette + Custom Color sliders preserve Strength/Size/HSB
        composeRule.onNodeWithTag("tab_vignette").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_vig_strength").performScrollTo().performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        val strengthSet = (vm.screenState.value as EditorScreenState.Ready).params.look.vignette.strength
        composeRule.onNodeWithTag("btn_custom_color").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_color_val").performScrollTo().performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_color_sat").performScrollTo().performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_color_hue").performScrollTo().performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        val vigAfterColor = (vm.screenState.value as EditorScreenState.Ready).params.look.vignette
        assertEquals("Custom color sliders must not reset vignette strength", strengthSet, vigAfterColor.strength)
        assertNotEquals("Custom color must change from default pure black", 0xFF000000L, vigAfterColor.colorArgb)
    }
}
