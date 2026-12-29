package com.example

import com.example.math.ArgbBuffer
import com.example.math.ReferenceRenderer
import com.example.math.RgbFloat
import com.example.math.SliderMath
import com.example.math.ToneMath
import com.example.model.AdjustParams
import com.example.model.AppJson
import com.example.model.AspectMode
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.SubjectParams
import com.example.model.ToneAdjust
import com.example.model.VignetteParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

class Round3Phase2RenderingTest {

    private fun rgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun chR(c: Int) = (c ushr 16) and 0xFF
    private fun chG(c: Int) = (c ushr 8) and 0xFF
    private fun chB(c: Int) = c and 0xFF

    private fun maxChDiff(a: Int, b: Int): Int = max(
        abs(chR(a) - chR(b)),
        max(abs(chG(a) - chG(b)), abs(chB(a) - chB(b)))
    )

    private fun buildSplitTestBuffers(): Triple<ArgbBuffer, ArgbBuffer, IntArray> {
        val w = 24
        val h = 24
        val src = IntArray(w * h)
        val mask = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                val r = 60 + x * 6
                val g = 90 + y * 5
                val b = 150 - x * 3
                src[idx] = rgb(r, g, b)
                val mByte = when {
                    x < 8 -> 0          // m = 0 (background)
                    x >= 16 -> 255      // m = 1 (subject)
                    else -> ((x - 7) * 28).coerceIn(1, 254) // soft edge
                }
                mask[idx] = rgb(mByte, mByte, mByte)
            }
        }
        return Triple(ArgbBuffer(w, h, src), ArgbBuffer(w, h, mask), mask)
    }

    @Test
    fun `subject-only edit leaves m=0 pixels unchanged and updates m=1 pixels`() {
        val (src, mask, maskPixels) = buildSplitTestBuffers()
        val g = Geometry(aspectMode = AspectMode.ORIGINAL)
        val vigOff = VignetteParams(enabled = false)
        val neutralOut = ReferenceRenderer.render(
            24, 24, src, src, mask,
            EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vigOff)),
            applyDither = false
        )
        val subjParams = EditParams(
            geometry = g,
            look = Look.NEUTRAL.copy(
                vignette = vigOff,
                adjust = AdjustParams(
                    subject = ToneAdjust(brightness = 55, contrast = 40, shadows = 30, highlights = -20, saturation = 50, warmth = 60)
                )
            )
        )
        val subjOut = ReferenceRenderer.render(24, 24, src, src, mask, subjParams, applyDither = false)

        var maxM0Diff = 0
        var maxM1Diff = 0
        for (i in src.pixels.indices) {
            val m = chR(maskPixels[i])
            val d = maxChDiff(neutralOut.pixels[i], subjOut.pixels[i])
            if (m == 0) maxM0Diff = max(maxM0Diff, d)
            if (m == 255) maxM1Diff = max(maxM1Diff, d)
        }
        assertTrue("Pixels with m=0 must be unchanged (max 1/255), got $maxM0Diff", maxM0Diff <= 1)
        assertTrue("Pixels with m=1 must change visibly, got $maxM1Diff", maxM1Diff >= 25)
    }

    @Test
    fun `background-only edit leaves m=1 pixels unchanged and updates m=0 pixels`() {
        val (src, mask, maskPixels) = buildSplitTestBuffers()
        val g = Geometry(aspectMode = AspectMode.ORIGINAL)
        val vigOff = VignetteParams(enabled = false)
        val neutralOut = ReferenceRenderer.render(
            24, 24, src, src, mask,
            EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vigOff)),
            applyDither = false
        )
        val bgParams = EditParams(
            geometry = g,
            look = Look.NEUTRAL.copy(
                vignette = vigOff,
                adjust = AdjustParams(
                    background = ToneAdjust(brightness = -55, contrast = 30, shadows = -40, highlights = -30, saturation = -60, warmth = -50)
                )
            )
        )
        val bgOut = ReferenceRenderer.render(24, 24, src, src, mask, bgParams, applyDither = false)

        var maxM1Diff = 0
        var maxM0Diff = 0
        for (i in src.pixels.indices) {
            val m = chR(maskPixels[i])
            val d = maxChDiff(neutralOut.pixels[i], bgOut.pixels[i])
            if (m == 255) maxM1Diff = max(maxM1Diff, d)
            if (m == 0) maxM0Diff = max(maxM0Diff, d)
        }
        assertTrue("Pixels with m=1 must be unchanged (max 1/255), got $maxM1Diff", maxM1Diff <= 1)
        assertTrue("Pixels with m=0 must change visibly, got $maxM0Diff", maxM0Diff >= 25)
    }

    @Test
    fun `all targets neutral renders identical to source with or without mask`() {
        val (src, mask, _) = buildSplitTestBuffers()
        val g = Geometry(aspectMode = AspectMode.ORIGINAL)
        val neutral = EditParams(geometry = g, look = Look.NEUTRAL)

        val outNoMask = ReferenceRenderer.render(24, 24, src, src, null, neutral, applyDither = false)
        val outWithMask = ReferenceRenderer.render(24, 24, src, src, mask, neutral, applyDither = false)

        for (i in src.pixels.indices) {
            assertEquals("No-mask neutral pixel $i drifted", src.pixels[i], outNoMask.pixels[i])
            assertEquals("Masked neutral pixel $i drifted", src.pixels[i], outWithMask.pixels[i])
        }
    }

    @Test
    fun `brightness curve hits exact 0 and 255, is monotonic across -100 to 100, and matches old formula inside +-60 across all 3 targets`() {
        val sample = RgbFloat(0.28f, 0.54f, 0.81f)

        // Exact endpoints on ToneMath
        val black = ToneMath.applyTone(sample, ToneAdjust(brightness = -100))
        assertEquals(0f, black.r, 0f)
        assertEquals(0f, black.g, 0f)
        assertEquals(0f, black.b, 0f)

        val white = ToneMath.applyTone(sample, ToneAdjust(brightness = 100))
        assertEquals(1f, white.r, 0f)
        assertEquals(1f, white.g, 0f)
        assertEquals(1f, white.b, 0f)

        // Monotonicity across full range -100..100 & exact match to old formula for |b| <= 0.6
        var prevR = -1f
        var prevG = -1f
        var prevB = -1f
        for (v in -100..100) {
            val out = ToneMath.applyTone(sample, ToneAdjust(brightness = v))
            assertTrue("R not monotonic at $v", out.r >= prevR - 1e-6f)
            assertTrue("G not monotonic at $v", out.g >= prevG - 1e-6f)
            assertTrue("B not monotonic at $v", out.b >= prevB - 1e-6f)
            prevR = out.r
            prevG = out.g
            prevB = out.b

            if (abs(v) <= 60) {
                if (v == 0) {
                    assertEquals(sample.r, out.r, 0f)
                    assertEquals(sample.g, out.g, 0f)
                    assertEquals(sample.b, out.b, 0f)
                } else {
                    val exp = 2f.pow(-0.8f * (v / 100f))
                    assertEquals(sample.r.pow(exp), out.r, 1e-6f)
                    assertEquals(sample.g.pow(exp), out.g, 1e-6f)
                    assertEquals(sample.b.pow(exp), out.b, 1e-6f)
                }
            }
        }

        // Verify exact 0 and 255 through ReferenceRenderer for image, subject (m=1), and background (m=0)
        val (src, mask, _) = buildSplitTestBuffers()
        val g = Geometry(aspectMode = AspectMode.ORIGINAL)
        val vigOff = VignetteParams(enabled = false)

        val imgMin = ReferenceRenderer.render(24, 24, src, src, mask, EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vigOff, adjust = AdjustParams(image = ToneAdjust(brightness = -100)))), false)
        val imgMax = ReferenceRenderer.render(24, 24, src, src, mask, EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vigOff, adjust = AdjustParams(image = ToneAdjust(brightness = 100)))), false)
        assertEquals(rgb(0, 0, 0), imgMin.pixels[0])
        assertEquals(rgb(255, 255, 255), imgMax.pixels[0])

        val subjMin = ReferenceRenderer.render(24, 24, src, src, mask, EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vigOff, adjust = AdjustParams(subject = ToneAdjust(brightness = -100)))), false)
        val subjMax = ReferenceRenderer.render(24, 24, src, src, mask, EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vigOff, adjust = AdjustParams(subject = ToneAdjust(brightness = 100)))), false)
        assertEquals(rgb(0, 0, 0), subjMin.pixels[12 * 24 + 20])
        assertEquals(rgb(255, 255, 255), subjMax.pixels[12 * 24 + 20])

        val bgMin = ReferenceRenderer.render(24, 24, src, src, mask, EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vigOff, adjust = AdjustParams(background = ToneAdjust(brightness = -100)))), false)
        val bgMax = ReferenceRenderer.render(24, 24, src, src, mask, EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vigOff, adjust = AdjustParams(background = ToneAdjust(brightness = 100)))), false)
        assertEquals(rgb(0, 0, 0), bgMin.pixels[12 * 24 + 2])
        assertEquals(rgb(255, 255, 255), bgMax.pixels[12 * 24 + 2])
    }

    @Test
    fun `no subject mask keeps subject and background values without rendering them`() {
        val (src, _, _) = buildSplitTestBuffers()
        val g = Geometry(aspectMode = AspectMode.ORIGINAL)
        val vigOff = VignetteParams(enabled = false)

        val imgTone = ToneAdjust(brightness = 25, contrast = -20, warmth = 35)
        val imgOnlyParams = EditParams(
            geometry = g,
            look = Look.NEUTRAL.copy(vignette = vigOff, adjust = AdjustParams(image = imgTone))
        )
        val combinedNoMaskParams = EditParams(
            geometry = g,
            look = Look.NEUTRAL.copy(
                vignette = vigOff,
                adjust = AdjustParams(
                    image = imgTone,
                    subject = ToneAdjust(brightness = 90, saturation = 100),
                    background = ToneAdjust(brightness = -100, warmth = -100)
                ),
                subject = SubjectParams(bgFillColorArgb = 0xFF123456L)
            )
        )

        val outImgOnly = ReferenceRenderer.render(24, 24, src, src, mask = null, imgOnlyParams, applyDither = false)
        val outCombinedNoMask = ReferenceRenderer.render(24, 24, src, src, mask = null, combinedNoMaskParams, applyDither = false)

        assertTrue(outCombinedNoMask.pixels.contentEquals(outImgOnly.pixels))
        assertEquals(90, combinedNoMaskParams.look.adjust.subject.brightness)
        assertEquals(-100, combinedNoMaskParams.look.adjust.background.brightness)
    }

    @Test
    fun `pass order computes A = Adj(I, image), S = Adj(A, subject), B = Adj(A, background), out = mix(B, S, m)`() {
        val src = ArgbBuffer(3, 1, intArrayOf(rgb(120, 100, 80), rgb(120, 100, 80), rgb(120, 100, 80)))
        val mask = ArgbBuffer(3, 1, intArrayOf(rgb(0, 0, 0), rgb(128, 128, 128), rgb(255, 255, 255)))
        val imgAdj = ToneAdjust(brightness = 30, contrast = 25, saturation = 20)
        val subjAdj = ToneAdjust(brightness = 20, warmth = 50)
        val bgAdj = ToneAdjust(brightness = -40, saturation = -50)

        val params = EditParams(
            geometry = Geometry(aspectMode = AspectMode.ORIGINAL),
            look = Look.NEUTRAL.copy(
                vignette = VignetteParams(enabled = false),
                adjust = AdjustParams(image = imgAdj, subject = subjAdj, background = bgAdj),
                subject = SubjectParams(edgeCleanup = 0)
            )
        )
        val out = ReferenceRenderer.render(3, 1, src, src, mask, params, applyDither = false)

        val inputRgb = RgbFloat(120f / 255f, 100f / 255f, 80f / 255f)
        val a = ToneMath.applyTone(inputRgb, imgAdj)
        val s = ToneMath.applyTone(a, subjAdj)
        val b = ToneMath.applyTone(a, bgAdj)
        val mMid = 128f / 255f
        val expectedMid = rgb(
            ((b.r + (s.r - b.r) * mMid) * 255f).roundToInt(),
            ((b.g + (s.g - b.g) * mMid) * 255f).roundToInt(),
            ((b.b + (s.b - b.b) * mMid) * 255f).roundToInt()
        )
        val expectedBg = rgb((b.r * 255f).roundToInt(), (b.g * 255f).roundToInt(), (b.b * 255f).roundToInt())
        val expectedSubj = rgb((s.r * 255f).roundToInt(), (s.g * 255f).roundToInt(), (s.b * 255f).roundToInt())

        assertTrue(maxChDiff(expectedBg, out.pixels[0]) <= 1)
        assertTrue(maxChDiff(expectedMid, out.pixels[1]) <= 1)
        assertTrue(maxChDiff(expectedSubj, out.pixels[2]) <= 1)
    }

    @Test
    fun `migrated old project renders within 2_255 of its pre-migration render`() {
        val (src, mask, maskPixels) = buildSplitTestBuffers()
        val legacyJson = """
            {
              "schemaVersion": 1,
              "geometry": { "aspectMode": "ORIGINAL" },
              "look": {
                "vignette": { "enabled": true, "strength": 85, "size": 45, "feather": 50 },
                "adjust": { "brightness": 35, "contrast": 25, "shadows": -40, "saturation": 15 },
                "subject": {
                  "protectVignette": true,
                  "protectBlur": true,
                  "protection": 80,
                  "subjectBrightness": 40,
                  "bgBrightness": -1.0,
                  "edgeSoftness": 30,
                  "edgeCleanup": 0
                }
              }
            }
        """.trimIndent()
        val migratedParams = AppJson.decodeFromString(EditParams.serializer(), legacyJson)
        val migratedRender = ReferenceRenderer.render(24, 24, src, src, mask, migratedParams, applyDither = false)

        // Compute pre-migration pixel expectation independently per pixel:
        // tonedI = old tone(brightness=35, contrast=25, shadows=-40, saturation=15)
        // subj = pow(tonedI, 2^(-0.8 * 0.40)), bg = 0, out = mix(bg, subj, m), vignette with 80% protection
        var maxDiff = 0
        for (py in 0 until 24) {
            for (px in 0 until 24) {
                val i = py * 24 + px
                val raw = src.pixels[i]
                val m = chR(maskPixels[i]) / 255f
                val toned = ToneMath.applyTone(
                    RgbFloat(chR(raw) / 255f, chG(raw) / 255f, chB(raw) / 255f),
                    ToneAdjust(brightness = 35, contrast = 25, shadows = -40, saturation = 15)
                )
                val sExp = 2f.pow(-0.8f * 0.40f)
                val subjR = toned.r.coerceAtLeast(1e-6f).pow(sExp)
                val subjG = toned.g.coerceAtLeast(1e-6f).pow(sExp)
                val subjB = toned.b.coerceAtLeast(1e-6f).pow(sExp)
                val compR = subjR * m
                val compG = subjG * m
                val compB = subjB * m
                val u = (px + 0.5f) / 24f
                val v = (py + 0.5f) / 24f
                val vigMix = com.example.math.VignetteMath.vignetteMixFactor(
                    px = u, py = v, outW = 24, outH = 24,
                    vignette = migratedParams.look.vignette,
                    subject = migratedParams.look.subject,
                    subjectMask = m
                )
                val preMigrationPx = rgb(
                    (SliderMath.clamp01(compR * (1f - vigMix)) * 255f).roundToInt(),
                    (SliderMath.clamp01(compG * (1f - vigMix)) * 255f).roundToInt(),
                    (SliderMath.clamp01(compB * (1f - vigMix)) * 255f).roundToInt()
                )
                maxDiff = max(maxDiff, maxChDiff(preMigrationPx, migratedRender.pixels[i]))
            }
        }
        assertTrue("Migrated project render diff=$maxDiff exceeds 2/255", maxDiff <= 2)
    }
}
