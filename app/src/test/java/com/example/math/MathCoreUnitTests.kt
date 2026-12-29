package com.example.math

import com.example.model.AdjustParams
import com.example.model.AppJson
import com.example.model.AspectMode
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.NormalizedPoint
import com.example.model.NormalizedRect
import com.example.model.Preset
import com.example.model.PresetsFile
import com.example.model.SubjectParams
import com.example.model.ToneAdjust
import com.example.model.VignetteParams
import com.example.model.VignetteShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

class MathCoreUnitTests {

    @Test
    fun `slider mappings endpoints and Classic Oval values`() {
        assertEquals(0f, SliderMath.unipolar(0), 1e-6f)
        assertEquals(1f, SliderMath.unipolar(100), 1e-6f)
        assertEquals(0.96f, SliderMath.unipolar(96), 1e-6f)

        assertEquals(-1f, SliderMath.bipolar(-100), 1e-6f)
        assertEquals(0f, SliderMath.bipolar(0), 1e-6f)
        assertEquals(1f, SliderMath.bipolar(100), 1e-6f)
        assertEquals(-0.58f, SliderMath.bipolar(-58), 1e-6f)

        assertEquals(0.2f, SliderMath.vignetteMidpoint(0), 1e-6f)
        assertEquals(1.6f, SliderMath.vignetteMidpoint(100), 1e-6f)
        assertEquals(0.9f, SliderMath.vignetteMidpoint(50), 1e-6f)

        assertEquals(0.02f, SliderMath.vignetteFeather(0), 1e-6f)
        assertEquals(1.50f, SliderMath.vignetteFeather(100), 1e-6f)
        assertEquals(0.7452f, SliderMath.vignetteFeather(49), 1e-5f)

        assertEquals(2f, SliderMath.vignetteRoundnessExponent(0), 1e-6f)
        assertEquals(12f, SliderMath.vignetteRoundnessExponent(100), 1e-6f)

        assertEquals(0.5f, SliderMath.vignetteStretchFactor(-100), 1e-6f)
        assertEquals(1f, SliderMath.vignetteStretchFactor(0), 1e-6f)
        assertEquals(2f, SliderMath.vignetteStretchFactor(100), 1e-6f)

        assertEquals(0f, SliderMath.blurRadiusPx(0, 1080), 1e-6f)
        assertEquals(0.08f * 1080f, SliderMath.blurRadiusPx(100, 1080), 1e-3f)
        assertEquals(0.05f, SliderMath.edgeSoftnessWidth(0), 1e-6f)
        assertEquals(0.55f, SliderMath.edgeSoftnessWidth(100), 1e-6f)
        assertEquals(0.20f, SliderMath.edgeSoftnessWidth(30), 1e-6f)
    }

    @Test
    fun `vignette mask Classic Oval reproduces section 3 table within 0_05`() {
        val outW = 1080
        val outH = 2400
        val classic = Look.CLASSIC_OVAL.vignette
        val table = listOf(
            0.55f to 0.97f,
            0.65f to 0.91f,
            0.75f to 0.81f,
            0.85f to 0.63f,
            0.95f to 0.42f,
            1.05f to 0.23f,
            1.15f to 0.11f,
            1.25f to 0.05f,
            1.35f to 0.04f,
            1.50f to 0.04f
        )
        for ((r, expectedFactor) in table) {
            // Move horizontally from center along +x by r * 0.5
            val px = classic.centerX + r * 0.5f
            val py = classic.centerY
            val mix = VignetteMath.vignetteMixFactor(
                px = px,
                py = py,
                outW = outW,
                outH = outH,
                vignette = classic,
                subject = Look.CLASSIC_OVAL.subject,
                subjectMask = 0f
            )
            val actualFactor = 1f - mix
            assertTrue(
                "At r=$r expected $expectedFactor got $actualFactor",
                abs(actualFactor - expectedFactor) <= 0.05f
            )
        }
    }

    @Test
    fun `vignette mask monotonic in r, circle and stretch radii, extreme roundness no NaN`() {
        val outW = 1080
        val outH = 2400
        val vig = Look.CLASSIC_OVAL.vignette
        var prevD = -1f
        for (i in 0..200) {
            val r = i / 100f
            val px = 0.5f + r * 0.5f
            val d = VignetteMath.vignetteMaskD(px, 0.48f, outW, outH, vig)
            assertTrue("d should be monotonic: prev=$prevD cur=$d at r=$r", d >= prevD - 1e-6f)
            prevD = d
        }

        // Circle: Rx = Ry = sqrt(W*H)/2 -> moving by sqrt(H/W)*0.5 along x gives r=1
        val circleVig = vig.copy(shape = VignetteShape.CIRCLE, centerX = 0.5f, centerY = 0.5f)
        val rCircle = sqrt(outW.toFloat() * outH.toFloat()) * 0.5f
        val pxAtR1 = 0.5f + rCircle / outW.toFloat()
        val pyAtR1 = 0.5f + rCircle / outH.toFloat()
        assertEquals(
            1f,
            VignetteMath.normalizedRadius(pxAtR1, 0.5f, 0.5f, 0.5f, outW, outH, VignetteShape.CIRCLE, 0, 0),
            1e-4f
        )
        assertEquals(
            1f,
            VignetteMath.normalizedRadius(0.5f, pyAtR1, 0.5f, 0.5f, outW, outH, VignetteShape.CIRCLE, 0, 0),
            1e-4f
        )

        // Stretch +100 doubles Rx, halves Ry
        assertEquals(
            0.5f,
            VignetteMath.normalizedRadius(1.0f, 0.5f, 0.5f, 0.5f, outW, outH, VignetteShape.OVAL, 0, 100),
            1e-4f
        )
        assertEquals(
            2.0f,
            VignetteMath.normalizedRadius(0.5f, 1.0f, 0.5f, 0.5f, outW, outH, VignetteShape.OVAL, 0, 100),
            1e-4f
        )

        // Roundness 100 at extreme dx/dy gives no NaN or Infinity
        val extremeRadii = listOf(
            VignetteMath.normalizedRadius(0.5f, 0.5f, 0.5f, 0.5f, outW, outH, VignetteShape.OVAL, 100, 0),
            VignetteMath.normalizedRadius(1000f, 0.5f, 0.5f, 0.5f, outW, outH, VignetteShape.OVAL, 100, -100),
            VignetteMath.normalizedRadius(0.5f, -1000f, 0.5f, 0.5f, outW, outH, VignetteShape.OVAL, 100, 100),
            VignetteMath.normalizedRadius(-500f, 500f, 0.5f, 0.5f, outW, outH, VignetteShape.OVAL, 100, 0)
        )
        for (rad in extremeRadii) {
            assertFalse("Radius must not be NaN", rad.isNaN())
            assertFalse("Radius must not be Infinite", rad.isInfinite())
        }
    }

    @Test
    fun `tone neutral is identity, Classic Oval shadows match section 3, 10000 random bounds`() {
        val neutral = ToneAdjust(0, 0, 0, 0, 0, 0)
        val rng = Random(42)
        for (i in 0 until 100) {
            val rgb = RgbFloat(rng.nextFloat(), rng.nextFloat(), rng.nextFloat())
            val out = ToneMath.applyTone(rgb, neutral)
            assertTrue(abs(out.r - rgb.r) <= 1f / 255f)
            assertTrue(abs(out.g - rgb.g) <= 1f / 255f)
            assertTrue(abs(out.b - rgb.b) <= 1f / 255f)
        }

        // Section 3 shadows table: luma 3% -> x0.66, 10% -> x0.72, 22% -> x0.82, 35%+ -> ~unchanged
        val classicAdj = Look.CLASSIC_OVAL.adjust.image
        val shadowChecks = listOf(
            0.03f to 0.66f,
            0.10f to 0.72f,
            0.22f to 0.82f,
            0.35f to 1.00f,
            0.60f to 1.00f
        )
        for ((luma, expectedScale) in shadowChecks) {
            val out = ToneMath.applyTone(RgbFloat(luma, luma, luma), classicAdj)
            val actualScale = out.r / luma
            assertTrue(
                "At luma=$luma expected $expectedScale got $actualScale",
                abs(actualScale - expectedScale) <= 0.05f
            )
        }

        // 10,000 randomized extremes never produce NaN or values outside 0..1
        val extremes = intArrayOf(-100, -50, 0, 50, 100)
        repeat(10_000) {
            val adj = ToneAdjust(
                brightness = extremes[rng.nextInt(extremes.size)],
                contrast = extremes[rng.nextInt(extremes.size)],
                shadows = extremes[rng.nextInt(extremes.size)],
                highlights = extremes[rng.nextInt(extremes.size)],
                saturation = extremes[rng.nextInt(extremes.size)],
                warmth = extremes[rng.nextInt(extremes.size)]
            )
            val rgb = RgbFloat(rng.nextFloat(), rng.nextFloat(), rng.nextFloat())
            val out = ToneMath.applyTone(rgb, adj)
            assertTrue(out.r in 0f..1f && out.g in 0f..1f && out.b in 0f..1f)
            assertFalse(out.r.isNaN() || out.g.isNaN() || out.b.isNaN())
        }
    }

    @Test
    fun `geometry frame always covered for 10000 random combinations and matrix inverse round-trips`() {
        val rng = Random(1234)
        val rotations = intArrayOf(0, 90, 180, 270)
        val aspects = AspectMode.entries.toTypedArray()

        repeat(10_000) {
            val srcW = rng.nextInt(400, 4000)
            val srcH = rng.nextInt(400, 4000)
            val screenW = 1080
            val screenH = 2400
            val aspect = aspects[rng.nextInt(aspects.size)]
            val rot90 = rotations[rng.nextInt(rotations.size)]
            val outSize = GeometryMath.outputSizeForAspect(aspect, screenW, screenH, srcW, srcH, rot90)

            val raw = Geometry(
                aspectMode = aspect,
                zoom = 1f + rng.nextFloat() * 7f,
                panX = (rng.nextFloat() - 0.5f) * 2f,
                panY = (rng.nextFloat() - 0.5f) * 2f,
                rotation90 = rot90,
                straighten = (rng.nextFloat() - 0.5f) * 90f,
                flipH = rng.nextBoolean()
            )
            val constrained = GeometryMath.constrain(raw, srcW, srcH, outSize.width, outSize.height)
            assertTrue(
                "Frame not covered for $constrained on src=${srcW}x$srcH out=${outSize.width}x${outSize.height}",
                GeometryMath.isFrameCovered(srcW, srcH, outSize.width, outSize.height, constrained, epsilon = 1e-4f)
            )

            // Verify matrix inverse round-trip on first 500 cases
            if (it < 500) {
                val mat = GeometryMath.frameToSourceMatrix(srcW, srcH, outSize.width, outSize.height, constrained)
                val inv = mat.invert()
                val u = rng.nextFloat()
                val v = rng.nextFloat()
                val mapped = mat.map(u, v)
                val roundTrip = inv.map(mapped.x, mapped.y)
                assertTrue(abs(roundTrip.x - u) <= 1e-4f)
                assertTrue(abs(roundTrip.y - v) <= 1e-4f)
            }
        }
    }

    @Test
    fun `smart crop covers face positions, multiple faces, no face, large face, landscape and portrait`() {
        val outW = 1080
        val outH = 2400

        // 1. Portrait 3:4 photo, face on left
        val leftFace = listOf(NormalizedRect(0.10f, 0.30f, 0.30f, 0.50f))
        val gLeft = SmartCropMath.computeSmartCrop(3000, 4000, outW, outH, faceBoxes = leftFace, subjectCentroid = null)
        assertTrue("Left face should pan left (negative panX), got ${gLeft.panX}", gLeft.panX < -0.1f)
        assertTrue(GeometryMath.isFrameCovered(3000, 4000, outW, outH, gLeft))

        // 2. Portrait 3:4 photo, face on right
        val rightFace = listOf(NormalizedRect(0.70f, 0.30f, 0.90f, 0.50f))
        val gRight = SmartCropMath.computeSmartCrop(3000, 4000, outW, outH, faceBoxes = rightFace, subjectCentroid = null)
        assertTrue("Right face should pan right (positive panX), got ${gRight.panX}", gRight.panX > 0.1f)

        // 3. Center face
        val centerFace = listOf(NormalizedRect(0.40f, 0.35f, 0.60f, 0.55f))
        val gCenter = SmartCropMath.computeSmartCrop(3000, 4000, outW, outH, faceBoxes = centerFace, subjectCentroid = null)
        assertTrue(abs(gCenter.panX) < 0.05f)

        // 4. Tall image (1:3) with face at top: vertical freedom puts face at 40% crop height and preserves headroom
        val topFace = listOf(NormalizedRect(0.40f, 0.10f, 0.60f, 0.16f))
        val gTop = SmartCropMath.computeSmartCrop(1000, 3000, outW, outH, faceBoxes = topFace, subjectCentroid = null)
        assertTrue("Top face should pan up (negative panY), got ${gTop.panY}", gTop.panY < -0.1f)
        assertTrue(GeometryMath.isFrameCovered(1000, 3000, outW, outH, gTop))

        // 5. Multiple faces: union center
        val multiFaces = listOf(
            NormalizedRect(0.20f, 0.30f, 0.30f, 0.45f),
            NormalizedRect(0.60f, 0.30f, 0.70f, 0.45f)
        )
        val gMulti = SmartCropMath.computeSmartCrop(4000, 3000, outW, outH, faceBoxes = multiFaces, subjectCentroid = null)
        // Union center X = 0.45 -> panX slightly negative
        assertEquals(-0.05f, gMulti.panX, 0.02f)

        // 6. No face, subject centroid present
        val gSubj = SmartCropMath.computeSmartCrop(4000, 3000, outW, outH, faceBoxes = emptyList(), subjectCentroid = NormalizedPoint(0.80f, 0.50f))
        assertTrue(gSubj.panX > 0.2f)

        // 7. No face, no subject -> centered
        val gNone = SmartCropMath.computeSmartCrop(4000, 3000, outW, outH, faceBoxes = emptyList(), subjectCentroid = null)
        assertEquals(0f, gNone.panX, 1e-5f)
        assertEquals(0f, gNone.panY, 1e-5f)

        // 8. Face larger than crop (in tall narrow image)
        val hugeFace = listOf(NormalizedRect(0.10f, 0.10f, 0.90f, 0.90f))
        val gLarge = SmartCropMath.computeSmartCrop(1000, 3000, outW, outH, faceBoxes = hugeFace, subjectCentroid = null)
        assertTrue(GeometryMath.isFrameCovered(1000, 3000, outW, outH, gLarge))
    }

    @Test
    fun `serialization round-trip ignores unknown keys and defaults missing keys`() {
        val original = EditParams(
            schemaVersion = 1,
            geometry = Geometry(aspectMode = AspectMode.RATIO_4_5, zoom = 2.5f, panX = 0.12f, panY = -0.08f, rotation90 = 90, straighten = -12.3f, flipH = true),
            look = BuiltInPresets.DREAMY.look
        )
        val jsonStr = AppJson.encodeToString(EditParams.serializer(), original)
        val decoded = AppJson.decodeFromString(EditParams.serializer(), jsonStr)
        assertEquals(original, decoded)

        val partialWithUnknown = """{"schemaVersion":1,"extraFutureField":"ignored","geometry":{"zoom":1.75,"unknownGeom":42}}"""
        val partialDecoded = AppJson.decodeFromString(EditParams.serializer(), partialWithUnknown)
        assertEquals(1.75f, partialDecoded.geometry.zoom, 1e-6f)
        assertEquals(AspectMode.RATIO_9_20, partialDecoded.geometry.aspectMode)
        assertEquals(Look.NEUTRAL, partialDecoded.look)

        val legacyScreen = AppJson.decodeFromString(EditParams.serializer(), """{"geometry":{"aspectMode":"SCREEN"}}""")
        assertEquals(AspectMode.RATIO_9_20, legacyScreen.geometry.aspectMode)

        val presetsFile = PresetsFile(
            presets = listOf(Preset(id = "u1", name = "My Mood", isBuiltIn = false, look = BuiltInPresets.SPOTLIGHT.look))
        )
        val pJson = AppJson.encodeToString(PresetsFile.serializer(), presetsFile)
        val pDecoded = AppJson.decodeFromString(PresetsFile.serializer(), pJson)
        assertEquals(presetsFile, pDecoded)
    }

    @Test
    fun `presets and default look never modify geometry`() {
        val customGeom = Geometry(
            aspectMode = AspectMode.RATIO_9_16,
            zoom = 2.2f,
            panX = 0.15f,
            panY = -0.10f,
            rotation90 = 270,
            straighten = 7.5f,
            flipH = true
        )
        val base = EditParams(geometry = customGeom, look = Look.CLASSIC_OVAL)
        for (preset in BuiltInPresets.ALL) {
            val applied = base.withLook(preset.look)
            assertEquals(customGeom, applied.geometry)
            assertTrue(applied.look.approxEquals(preset.look))
        }
    }

    @Test
    fun `undo redo stack coalescing limit 100 and redo cleared on new edit`() {
        val initial = EditParams()
        val history = UndoHistory(initial, maxStates = 100)
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)

        // Coalescing same key keeps single undo step
        history.push(initial.copy(look = initial.look.copy(vignette = initial.look.vignette.copy(strength = 50))), coalesceKey = "strength")
        history.push(initial.copy(look = initial.look.copy(vignette = initial.look.vignette.copy(strength = 60))), coalesceKey = "strength")
        assertEquals(1, history.undoCount)
        assertEquals(60, history.current.look.vignette.strength)

        history.endCoalescing()
        history.push(initial.copy(look = initial.look.copy(vignette = initial.look.vignette.copy(size = 80))))
        assertEquals(2, history.undoCount)

        val undone = history.undo()
        assertNotNull(undone)
        assertEquals(60, undone!!.look.vignette.strength)
        assertEquals(50, undone.look.vignette.size)
        assertTrue(history.canRedo)

        // New edit clears redo
        history.push(initial.copy(look = initial.look.copy(blur = initial.look.blur.copy(amount = 30))))
        assertFalse(history.canRedo)
        assertNull(history.redo())

        // Limit 100 states
        history.reset(initial)
        for (i in 1..150) {
            history.push(initial.copy(look = initial.look.copy(adjust = initial.look.adjust.copy(image = ToneAdjust(brightness = i % 100)))))
        }
        assertEquals(99, history.undoCount) // maxStates = 100 total entries -> 99 undo steps

        // Coalescing back to base state eliminates redundant duplicate state
        history.reset(initial)
        val step1 = initial.copy(look = initial.look.copy(vignette = initial.look.vignette.copy(strength = 40)))
        history.push(step1, coalesceKey = "strength")
        assertTrue(history.canUndo)
        history.push(initial, coalesceKey = "strength")
        assertFalse("Coalescing back to previous state must leave stack clean", history.canUndo)
    }

    @Test
    fun `rotate90CW and flipHorizontal satisfy D4 group and preserve center source coordinate`() {
        val srcW = 3000
        val srcH = 2000
        val outW = 1080
        val outH = 2400

        for (flip in listOf(false, true)) {
            var g = GeometryMath.constrain(
                Geometry(aspectMode = AspectMode.RATIO_9_20, zoom = 2.0f, panX = 0.08f, panY = -0.05f, rotation90 = 0, straighten = 11f, flipH = flip),
                srcW, srcH, outW, outH
            )
            val startCenter = GeometryMath.frameToSourceMatrix(srcW, srcH, outW, outH, g).map(0.5f, 0.5f)
            val startTopLeft = GeometryMath.frameToSourceMatrix(srcW, srcH, outW, outH, g).map(0.0f, 0.0f)

            // 1st 90 deg CW rotation on a square output frame: new top-right (1, 0) must sample old top-left (0, 0)
            val sqGeom = Geometry(aspectMode = AspectMode.RATIO_1_1, zoom = 2.0f, panX = 0.05f, panY = -0.04f, rotation90 = 0, straighten = 0f, flipH = flip)
            val sqRot1 = GeometryMath.rotate90CW(sqGeom, srcW, srcH, 1000, 1000)
            val oldTL = GeometryMath.frameToSourceMatrix(srcW, srcH, 1000, 1000, sqGeom).map(0f, 0f)
            val newTR = GeometryMath.frameToSourceMatrix(srcW, srcH, 1000, 1000, sqRot1).map(1f, 0f)
            assertEquals("90CW must move top-left to top-right even when flipH=$flip", oldTL.x, newTR.x, 1e-3f)
            assertEquals("90CW must move top-left to top-right even when flipH=$flip", oldTL.y, newTR.y, 1e-3f)

            // 4 CW rotations return to start geometry (pan + rotation90)
            repeat(4) {
                g = GeometryMath.rotate90CW(g, srcW, srcH, outW, outH)
                assertTrue(GeometryMath.isFrameCovered(srcW, srcH, outW, outH, g))
            }
            val endCenter = GeometryMath.frameToSourceMatrix(srcW, srcH, outW, outH, g).map(0.5f, 0.5f)
            val endTopLeft = GeometryMath.frameToSourceMatrix(srcW, srcH, outW, outH, g).map(0.0f, 0.0f)
            assertEquals(startCenter.x, endCenter.x, 1e-3f)
            assertEquals(startCenter.y, endCenter.y, 1e-3f)
            assertEquals(startTopLeft.x, endTopLeft.x, 1e-3f)
            assertEquals(startTopLeft.y, endTopLeft.y, 1e-3f)
        }

        // Flip horizontal twice returns identically across all rotation90 values
        for (rot in listOf(0, 90, 180, 270)) {
            val orig = GeometryMath.constrain(
                Geometry(zoom = 2.0f, panX = 0.07f, panY = -0.04f, rotation90 = rot, flipH = false),
                srcW, srcH, outW, outH
            )
            val once = GeometryMath.flipHorizontal(orig, srcW, srcH, outW, outH)
            val twice = GeometryMath.flipHorizontal(once, srcW, srcH, outW, outH)
            assertEquals(orig.panX, twice.panX, 1e-4f)
            assertEquals(orig.panY, twice.panY, 1e-4f)
            assertEquals(orig.flipH, twice.flipH)
        }
    }

    @Test
    fun `focal zoom and pan delta preserve under-finger source coordinate`() {
        val srcW = 3000
        val srcH = 4000
        val outW = 1080
        val outH = 2400

        // Centered crop zoomed 2x -> zoom further to 3.5x at focal (0.4, 0.45) stays anchored on source
        val gStart = Geometry(zoom = 2.5f, panX = 0f, panY = 0f, straighten = 8f)
        val focal = Vec2(0.42f, 0.48f)
        val srcBefore = GeometryMath.frameToSourceMatrix(srcW, srcH, outW, outH, gStart).map(focal.x, focal.y)
        val gZoomed = GeometryMath.zoomAtFocalPoint(gStart, 3.5f, focal, srcW, srcH, outW, outH)
        val srcAfter = GeometryMath.frameToSourceMatrix(srcW, srcH, outW, outH, gZoomed).map(focal.x, focal.y)
        assertEquals(srcBefore.x, srcAfter.x, 1e-3f)
        assertEquals(srcBefore.y, srcAfter.y, 1e-3f)

        // Pan delta moves frame such that finger target remains anchored across straighten & rotation
        val gPanStart = Geometry(zoom = 3.0f, rotation90 = 90, straighten = 15f)
        val dx = 0.05f
        val dy = -0.04f
        val pBefore = GeometryMath.frameToSourceMatrix(srcW, srcH, outW, outH, gPanStart).map(0.5f, 0.5f)
        val gPanned = GeometryMath.panByFrameDelta(gPanStart, dx, dy, srcW, srcH, outW, outH)
        val pAfter = GeometryMath.frameToSourceMatrix(srcW, srcH, outW, outH, gPanned).map(0.5f + dx, 0.5f + dy)
        assertEquals(pBefore.x, pAfter.x, 1e-3f)
        assertEquals(pBefore.y, pAfter.y, 1e-3f)
    }

    @Test
    fun `outputSizeForAspect handles all aspect modes and rotated ORIGINAL`() {
        val r920 = GeometryMath.outputSizeForAspect(AspectMode.RATIO_9_20, 1080, 2424, 4000, 3000, 0, false)
        assertEquals(SizeInt(1080, 2400), r920)

        val r916 = GeometryMath.outputSizeForAspect(AspectMode.RATIO_9_16, 1080, 2424, 4000, 3000, 0, false)
        assertEquals(SizeInt(1080, 1920), r916)

        val r45 = GeometryMath.outputSizeForAspect(AspectMode.RATIO_4_5, 1080, 2424, 4000, 3000, 0, false)
        assertEquals(SizeInt(1080, 1350), r45)

        val r11 = GeometryMath.outputSizeForAspect(AspectMode.RATIO_1_1, 1080, 2424, 4000, 3000, 0, false)
        assertEquals(SizeInt(1080, 1080), r11)

        val origLand = GeometryMath.outputSizeForAspect(AspectMode.ORIGINAL, 1080, 2424, 4000, 2000, 0, false)
        assertEquals(SizeInt(2160, 1080), origLand)

        val origRotated = GeometryMath.outputSizeForAspect(AspectMode.ORIGINAL, 1080, 2424, 4000, 2000, 90, false)
        assertEquals(SizeInt(1080, 2160), origRotated)
    }

    @Test
    fun `smart crop respects rotation90 and flipH on face coordinates`() {
        val outW = 1080
        val outH = 2400
        // Face is near bottom-right of original 4000x3000 landscape photo
        val face = listOf(NormalizedRect(0.75f, 0.70f, 0.90f, 0.90f))
        // After flipH = true at rotation90 = 0, face moves to left side -> negative panX
        val gFlipped = SmartCropMath.computeSmartCrop(4000, 3000, outW, outH, flipH = true, faceBoxes = face, subjectCentroid = null)
        assertTrue("Flipped right face should pan left, got ${gFlipped.panX}", gFlipped.panX < -0.2f)

        // After rotation90 = 180, face moves to top-left -> negative panX
        val gRot180 = SmartCropMath.computeSmartCrop(4000, 3000, outW, outH, rotation90 = 180, faceBoxes = face, subjectCentroid = null)
        assertTrue("180-rotated bottom-right face should pan left, got ${gRot180.panX}", gRot180.panX < -0.2f)
    }

    @Test
    fun `ReferenceRenderer validates Classic Oval diagonal falloff, subject protection, eye toggle, and blur link`() {
        val w = 270
        val h = 600
        val grey = 200
        val srcPixels = IntArray(w * h) { (0xFF shl 24) or (grey shl 16) or (grey shl 8) or grey }
        val srcBuf = ArgbBuffer(w, h, srcPixels)
        val blurPixels = IntArray(w * h) { (0xFF shl 24) or (50 shl 16) or (200 shl 8) or 50 }
        val blurBuf = ArgbBuffer(w, h, blurPixels)
        val fullMask = ArgbBuffer(w, h, IntArray(w * h) { 0xFFFFFFFF.toInt() })

        // 1. Classic Oval diagonal falloff check (matching updated SelfTestRunner)
        val classicParams = EditParams(look = Look.CLASSIC_OVAL)
        val table = listOf(
            0.55f to 0.97f, 0.65f to 0.91f, 0.75f to 0.81f,
            0.85f to 0.63f, 0.95f to 0.42f, 1.05f to 0.23f,
            1.15f to 0.11f, 1.25f to 0.05f, 1.35f to 0.04f
        )
        val invSqrt2 = 0.70710677f
        for ((r, expected) in table) {
            val u = (0.50f + r * invSqrt2 * 0.5f).coerceIn(0f, 0.999f)
            val v = (0.48f + r * invSqrt2 * 0.5f).coerceIn(0f, 0.999f)
            val px = (u * w).toInt().coerceIn(0, w - 1)
            val py = (v * h).toInt().coerceIn(0, h - 1)
            val outPixel = ReferenceRenderer.renderPixel(px, py, w, h, srcBuf, srcBuf, null, classicParams, applyDither = false)
            val actual = ((outPixel ushr 8) and 0xFF) / 200f
            assertTrue("Diagonal r=$r expected $expected got $actual", abs(actual - expected) <= 0.05f)
        }

        // 2. Vignette eye toggle off removes vignette even at strength=100
        val eyeOff = EditParams(look = Look.NEUTRAL.copy(vignette = Look.CLASSIC_OVAL.vignette.copy(enabled = false, strength = 100)))
        val cornerOff = ReferenceRenderer.renderPixel(0, 0, w, h, srcBuf, srcBuf, null, eyeOff)
        assertEquals(200, (cornerOff ushr 16) and 0xFF)

        // 3. Subject protection blocks vignette and blur inside mask=1 when protection=100
        val protectedLook = EditParams(
            look = Look.NEUTRAL.copy(
                vignette = VignetteParams(enabled = true, strength = 100, size = 20, feather = 20),
                blur = Look.NEUTRAL.blur.copy(amount = 80, linked = true),
                subject = SubjectParams(protectVignette = true, protectBlur = true, vignetteProtection = 100, blurProtection = 100)
            )
        )
        val cornerProtected = ReferenceRenderer.renderPixel(0, 0, w, h, srcBuf, blurBuf, fullMask, protectedLook)
        assertEquals(200, (cornerProtected ushr 16) and 0xFF)
        assertEquals(200, (cornerProtected ushr 8) and 0xFF)

        // With subject protection off, blur & vignette both take effect at corner
        val unprotected = protectedLook.copy(
            look = protectedLook.look.copy(subject = SubjectParams(protectVignette = false, protectBlur = false, vignetteProtection = 100, blurProtection = 100))
        )
        val cornerUnprotected = ReferenceRenderer.renderPixel(0, 0, w, h, srcBuf, blurBuf, fullMask, unprotected)
        assertTrue(((cornerUnprotected ushr 8) and 0xFF) < 20)

        // 4. White Fade shifts corner upward toward 255
        val whiteFade = EditParams(look = BuiltInPresets.WHITE_FADE.look)
        val wfCorner = ReferenceRenderer.renderPixel(0, 0, w, h, srcBuf, srcBuf, null, whiteFade)
        assertTrue(((wfCorner ushr 16) and 0xFF) > 230)

        // 5. SliderMath edge cases
        assertEquals(0f, SliderMath.clamp01(Float.NaN), 1e-6f)
        assertEquals(0f, SliderMath.clamp01(-1f), 1e-6f)
        assertEquals(1f, SliderMath.clamp01(2f), 1e-6f)
        assertEquals(50, SliderMath.snapInt(52, 50))
        assertEquals(53, SliderMath.snapInt(53, 50))
    }

    @Test
    fun `adversarial UndoHistory empty stacks, straightened focal zoom clamp, degenerate sizes, and unlinked blurMix`() {
        // 1. Empty UndoHistory behavior & reset
        val h = UndoHistory(EditParams(), maxStates = 5)
        assertNull(h.undo())
        assertNull(h.redo())
        h.push(EditParams(geometry = Geometry(zoom = 2f)))
        assertEquals(1, h.undoCount)
        h.reset(EditParams())
        assertFalse(h.canUndo)
        assertFalse(h.canRedo)

        // 2. zoomAtFocalPoint with straighten=35deg and targetZoom below minZ clamps cleanly & preserves coverage
        val srcW = 3000
        val srcH = 4000
        val outW = 1080
        val outH = 2400
        val minZ = GeometryMath.minZoomForStraighten(srcW, srcH, outW, outH, 0, 35f)
        val gCur = GeometryMath.constrain(Geometry(zoom = 3f, straighten = 35f, panX = 0.05f, panY = -0.05f), srcW, srcH, outW, outH)
        val gZoomedOut = GeometryMath.zoomAtFocalPoint(gCur, 1.0f, Vec2(0.3f, 0.7f), srcW, srcH, outW, outH)
        assertTrue(gZoomedOut.zoom >= minZ - 1e-3f)
        assertTrue(GeometryMath.isFrameCovered(srcW, srcH, outW, outH, gZoomedOut))

        // 3. Degenerate 0x0 or 1x1 inputs never divide by zero or produce NaN
        val degOut = GeometryMath.outputSizeForAspect(AspectMode.ORIGINAL, 0, 0, 0, 0, 90)
        assertTrue(degOut.width >= 1 && degOut.height >= 1)
        val degMat = GeometryMath.frameToSourceMatrix(1, 1, 1, 1, Geometry())
        val degPt = degMat.map(0.5f, 0.5f)
        assertFalse(degPt.x.isNaN() || degPt.y.isNaN())

        // 4. Unlinked blurMixFactor uses blur.size/feather independently of vignette.size/feather
        val vig = VignetteParams(enabled = true, strength = 100, size = 10, feather = 10, centerX = 0.5f, centerY = 0.5f)
        val unlinkedBlur = com.example.model.BlurParams(amount = 80, linked = false, size = 95, feather = 10)
        val subj = SubjectParams(protectVignette = false, protectBlur = false, vignetteProtection = 0, blurProtection = 0)
        val edgeBlur = VignetteMath.blurMixFactor(0.95f, 0.5f, outW, outH, vig, unlinkedBlur, subj, 0f)
        val edgeVig = VignetteMath.vignetteMixFactor(0.95f, 0.5f, outW, outH, vig, subj, 0f)
        assertTrue("Expected tight vignette (edgeVig=$edgeVig) and wide unlinked blur (edgeBlur=$edgeBlur)", edgeVig > 0.8f && edgeBlur < 0.2f)
    }

    @Test
    fun `orientation 7 cases stay at least 15 percent from edges and ReferenceRenderer matches GeometryMath matrix`() {
        val srcW = 360
        val srcH = 420
        val outW = 180
        val outH = 400
        val markerU = 0.55f
        val markerV = 0.44f
        val radiusPx = 12f

        // Synthetic red marker on dark blue/grey background in ArgbBuffer
        val srcPixels = IntArray(srcW * srcH) { idx ->
            val x = (idx % srcW) + 0.5f
            val y = (idx / srcW) + 0.5f
            val dx = x - srcW * markerU
            val dy = y - srcH * markerV
            if (dx * dx + dy * dy <= radiusPx * radiusPx) {
                (0xFF shl 24) or (252 shl 16) or (56 shl 8) or 40
            } else {
                (0xFF shl 24) or (24 shl 16) or (28 shl 8) or 36
            }
        }
        val srcBuf = ArgbBuffer(srcW, srcH, srcPixels)

        val cases = listOf(
            "rot90" to Geometry(rotation90 = 90),
            "rot180" to Geometry(rotation90 = 180),
            "rot270" to Geometry(rotation90 = 270),
            "flipH" to Geometry(flipH = true),
            "str+30" to Geometry(straighten = 30f),
            "str-30" to Geometry(straighten = -30f),
            "combo" to Geometry(zoom = 1.3f, rotation90 = 90, flipH = true, straighten = 15f)
        )

        for ((label, rawGeom) in cases) {
            val geom = GeometryMath.constrain(rawGeom, srcW, srcH, outW, outH)
            val mat = GeometryMath.frameToSourceMatrix(srcW, srcH, outW, outH, geom)
            val expUv = mat.invert().map(markerU, markerV)
            assertTrue("Case $label predicted u=${expUv.x} violates 15% edge margin", expUv.x in 0.15f..0.85f)
            assertTrue("Case $label predicted v=${expUv.y} violates 15% edge margin", expUv.y in 0.15f..0.85f)

            val rendered = ReferenceRenderer.render(
                outW = outW,
                outH = outH,
                source = srcBuf,
                params = EditParams(geometry = geom, look = Look.NEUTRAL),
                applyDither = false
            )
            var sumW = 0.0
            var sumX = 0.0
            var sumY = 0.0
            var count = 0
            for (py in 0 until outH) {
                for (px in 0 until outW) {
                    val c = rendered.pixels[py * outW + px]
                    val r = (c ushr 16) and 0xFF
                    val g = (c ushr 8) and 0xFF
                    val b = c and 0xFF
                    val dom = r - kotlin.math.max(g, b)
                    if (r > 180 && dom > 100) {
                        sumW += dom
                        sumX += dom * (px + 0.5)
                        sumY += dom * (py + 0.5)
                        count++
                    }
                }
            }
            assertTrue("Case $label should detect marker pixels, got $count", count >= 4)
            val detX = (sumX / sumW).toFloat()
            val detY = (sumY / sumW).toFloat()
            val errPx = kotlin.math.hypot(detX - expUv.x * outW, detY - expUv.y * outH)
            assertTrue("Case $label centroid err=${errPx}px exceeds 1.5px", errPx <= 1.5f)
        }
    }

    @Test
    fun `SubjectCompositeMath handles black and white background, fill color, 50_50 edge decontamination, and dither guard`() {
        val sample = RgbFloat(0.25f, 0.65f, 0.45f)
        val bgEst = RgbFloat(0.05f, 0.90f, 0.10f)

        // 1. Neutral identity
        val neutralOut = SubjectCompositeMath.composite(sample, bgEst, maskM = 0.5f, look = Look.NEUTRAL)
        assertEquals(sample.r, neutralOut.r, 1e-6f)
        assertEquals(sample.g, neutralOut.g, 1e-6f)
        assertEquals(sample.b, neutralOut.b, 1e-6f)

        // 2. background brightness = -100 forces pure black on mask == 0
        val blkLook = Look(adjust = AdjustParams(background = ToneAdjust(brightness = -100)))
        val blkOut = SubjectCompositeMath.composite(sample, bgEst, maskM = 0f, look = blkLook)
        assertEquals(0f, blkOut.r, 1e-6f)
        assertEquals(0f, blkOut.g, 1e-6f)
        assertEquals(0f, blkOut.b, 1e-6f)

        // 3. background brightness = +100 forces pure white on mask == 0
        val whtLook = Look(adjust = AdjustParams(background = ToneAdjust(brightness = 100)))
        val whtOut = SubjectCompositeMath.composite(sample, bgEst, maskM = 0f, look = whtLook)
        assertEquals(1f, whtOut.r, 1e-6f)
        assertEquals(1f, whtOut.g, 1e-6f)
        assertEquals(1f, whtOut.b, 1e-6f)

        // 4. bgFillColorArgb at background brightness = -100 applies exact fill color on background
        val fillLook = Look(
            adjust = AdjustParams(background = ToneAdjust(brightness = -100)),
            subject = SubjectParams(bgFillColorArgb = 0xFF336699L)
        )
        val fillOut = SubjectCompositeMath.composite(sample, bgEst, maskM = 0f, look = fillLook)
        assertEquals(0x33 / 255f, fillOut.r, 1e-4f)
        assertEquals(0x66 / 255f, fillOut.g, 1e-4f)
        assertEquals(0x99 / 255f, fillOut.b, 1e-4f)

        // 5. Edge decontamination on 50/50 mix of pure white FG and pure green BG recovers white
        val trueFg = RgbFloat(1f, 1f, 1f)
        val trueBg = RgbFloat(0f, 1f, 0f)
        val mixed = RgbFloat(0.5f, 1f, 0.5f)
        val recovered = SubjectCompositeMath.decontaminateForeground(mixed, trueBg, maskM = 0.5f, cleanup01 = 1f)
        assertEquals(trueFg.r, recovered.r, 1e-5f)
        assertEquals(trueFg.g, recovered.g, 1e-5f)
        assertEquals(trueFg.b, recovered.b, 1e-5f)

        // 6. Dither guard zeros exact 0 and 1 channels, allows interior
        assertEquals(0f, SubjectCompositeMath.ditherChannelMask(0f), 1e-6f)
        assertEquals(0f, SubjectCompositeMath.ditherChannelMask(1f), 1e-6f)
        assertEquals(1f, SubjectCompositeMath.ditherChannelMask(0.5f), 1e-6f)
    }
}
