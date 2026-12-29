package com.example.math

import com.example.model.BlurParams
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.SubjectParams
import com.example.renderer.SourceBlurEngine
import com.example.vision.MaskRefiner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class Phase2BlurMathJvmTest {

    @Test
    fun `SourceBlurEngine math handles 2000 random and extreme inputs without NaN or recomputing on Protection`() {
        val rng = Random(202602)
        val scratch = FloatArray(64 * 64)
        val buffer = FloatArray(64 * 64)

        val extremeAmounts = intArrayOf(0, 1, 100)
        val extremeRadii = intArrayOf(0, 1, 64, 500, 10_000)

        for (i in 0 until 2000) {
            val amount = if (i < extremeAmounts.size) extremeAmounts[i] else rng.nextInt(0, 101)
            val srcW = if (i % 20 == 0) 0 else rng.nextInt(8, 4000)
            val srcH = if (i % 21 == 0) 0 else rng.nextInt(8, 4000)
            val outW = if (i % 22 == 0) 0 else rng.nextInt(8, 2400)
            val outH = if (i % 23 == 0) 0 else rng.nextInt(8, 2400)
            val params = EditParams(
                geometry = Geometry(
                    zoom = if (i % 15 == 0) 1f else 1f + rng.nextFloat() * 7f,
                    rotation90 = (rng.nextInt(4)) * 90,
                    straighten = rng.nextFloat() * 90f - 45f
                ),
                look = Look(
                    blur = BlurParams(
                        amount = amount,
                        size = rng.nextInt(0, 101),
                        feather = rng.nextInt(0, 101),
                        linked = rng.nextBoolean()
                    ),
                    subject = SubjectParams(
                        protectBlur = rng.nextBoolean(),
                        blurProtection = rng.nextInt(0, 101)
                    )
                )
            )
            val r = SourceBlurEngine.computeRadiusSourcePx(srcW, srcH, outW, outH, params)
            assertTrue("Radius must be finite and >= 0, got $r", r.isFinite() && r >= 0f)
            if (amount == 0) {
                assertEquals(0f, r, 0f)
            }

            if (i < 200) {
                for (j in buffer.indices) {
                    buffer[j] = if (j % 17 == 0) 1f else 0.25f
                }
                val testR = if (i < extremeRadii.size) extremeRadii[i] else rng.nextInt(0, 300)
                SourceBlurEngine.boxBlur3Pass(buffer, 64, 64, testR, scratch)
                for (v in buffer) {
                    assertTrue("boxBlur3Pass produced non-finite value $v at radius=$testR", v.isFinite())
                }
            }
        }

        // Protection is shader-side only: changing Protection must never invalidate BlurKey
        val p0 = EditParams(look = Look(blur = BlurParams(amount = 50), subject = SubjectParams(protectBlur = true, blurProtection = 0)))
        val p100 = p0.copy(look = p0.look.copy(subject = p0.look.subject.copy(blurProtection = 100)))
        val r0 = SourceBlurEngine.computeRadiusSourcePx(1080, 1440, 1080, 2400, p0)
        val r100 = SourceBlurEngine.computeRadiusSourcePx(1080, 1440, 1080, 2400, p100)
        assertEquals(r0, r100, 0f)

        val key0 = SourceBlurEngine.BlurKey(r0, protectBlur = true, maskVersion = 1)
        val key100 = SourceBlurEngine.BlurKey(r100, protectBlur = true, maskVersion = 1)
        assertFalse(key100.needsRecompute(key0, amount = 50))
        assertFalse(SourceBlurEngine.BlurKey(Float.NaN, protectBlur = true, maskVersion = 1).needsRecompute(key0, amount = 0))
    }

    @Test
    fun `MaskRefiner handles extremes 0, 100, -100 and NaN confidence without throwing`() {
        val w = 32
        val h = 32
        val conf = FloatArray(w * h) { idx ->
            when (idx % 19) {
                0 -> Float.NaN
                1 -> Float.POSITIVE_INFINITY
                2 -> -5f
                3 -> 5f
                else -> if ((idx / w) in 8..24 && (idx % w) in 8..24) 1f else 0f
            }
        }
        val cases = listOf(
            0 to 0,
            100 to 100,
            100 to -100,
            0 to -100,
            0 to 100,
            1 to 1
        )
        for ((soft, shift) in cases) {
            val out = MaskRefiner.applyEdgeShiftAndSoftness(conf, w, h, edgeSoftness = soft, edgeShift = shift)
            assertEquals(w * h, out.size)
            for (v in out) {
                assertTrue("MaskRefiner output must be finite in [0,1], got $v", v.isFinite() && v in 0f..1f)
            }
        }
    }
}
