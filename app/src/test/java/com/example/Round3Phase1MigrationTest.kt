package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.AdjustParams
import com.example.model.AdjustTarget
import com.example.model.AppJson
import com.example.model.BlurParams
import com.example.model.EditParams
import com.example.model.Look
import com.example.model.SubjectParams
import com.example.model.ToneAdjust
import com.example.model.VignetteParams
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Round3Phase1MigrationTest {

    @Test
    fun `neutral Look equals Look_NEUTRAL across every nested class`() {
        val fresh = Look()
        assertEquals(Look.NEUTRAL, fresh)
        assertTrue(fresh.adjust.isNeutral())
        assertTrue(fresh.adjust.image.isNeutral())
        assertTrue(fresh.adjust.subject.isNeutral())
        assertTrue(fresh.adjust.background.isNeutral())
        assertEquals(ToneAdjust.NEUTRAL, fresh.adjust.forTarget(AdjustTarget.IMAGE))
        assertEquals(ToneAdjust.NEUTRAL, fresh.adjust.forTarget(AdjustTarget.SUBJECT))
        assertEquals(ToneAdjust.NEUTRAL, fresh.adjust.forTarget(AdjustTarget.BACKGROUND))
        assertEquals(100, fresh.subject.vignetteProtection)
        assertEquals(100, fresh.subject.blurProtection)
        assertNotEquals(Look.NEUTRAL, Look.CLASSIC_OVAL)
    }

    @Test
    fun `migrates legacy subjectBrightness, bgBrightness int and float, bgSaturation, shared protection, flat adjust, and missing keys`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = ProjectRepository(context)
        val bmp = SyntheticPhotoGenerator.generateFlatGrey(120, 160, 128)
        val proj = try {
            repo.createProjectFromBitmap(bmp, Look.NEUTRAL, null)
        } finally {
            bmp.recycle()
        }

        try {
            // 1. Legacy project with integer bgBrightness, subjectBrightness, bgSaturation, shared protection, flat adjust
            val legacyIntJson = """
                {
                  "schemaVersion": 1,
                  "geometry": {"aspectMode": "RATIO_9_20"},
                  "look": {
                    "vignette": {"strength": 80},
                    "adjust": {"brightness": 15, "shadows": -40},
                    "subject": {
                      "protectVignette": true,
                      "protectBlur": false,
                      "protection": 64,
                      "bgBrightness": -60,
                      "bgSaturation": -35,
                      "subjectBrightness": 28,
                      "bgFillColorArgb": 4281558681,
                      "edgeSoftness": 45
                    }
                  }
                }
            """.trimIndent()
            File(proj.folder, "params.json").writeText(legacyIntJson)
            val loadedInt = checkNotNull(repo.loadProject(proj.id))
            val lookInt = loadedInt.params.look
            assertEquals(15, lookInt.adjust.image.brightness)
            assertEquals(-40, lookInt.adjust.image.shadows)
            assertEquals(0, lookInt.adjust.image.contrast)
            assertEquals(28, lookInt.adjust.subject.brightness)
            assertEquals(0, lookInt.adjust.subject.contrast)
            assertEquals(-60, lookInt.adjust.background.brightness)
            assertEquals(-35, lookInt.adjust.background.saturation)
            assertEquals(64, lookInt.subject.vignetteProtection)
            assertEquals(64, lookInt.subject.blurProtection)
            assertTrue(lookInt.subject.protectVignette)
            assertEquals(false, lookInt.subject.protectBlur)
            assertEquals(0xFF336699L, lookInt.subject.bgFillColorArgb)
            assertEquals(45, lookInt.subject.edgeSoftness)

            // 2. Legacy project with normalized float bgBrightness a in (-1..1) -> a * 100
            val legacyFloatJson = """
                {
                  "schemaVersion": 1,
                  "look": {
                    "subject": {
                      "protection": 42,
                      "bgBrightness": -0.75,
                      "bgSaturation": -25,
                      "subjectBrightness": 12
                    }
                  }
                }
            """.trimIndent()
            File(proj.folder, "params.json").writeText(legacyFloatJson)
            val loadedFloat = checkNotNull(repo.loadProject(proj.id))
            assertEquals(-75, loadedFloat.params.look.adjust.background.brightness)
            assertEquals(-25, loadedFloat.params.look.adjust.background.saturation)
            assertEquals(12, loadedFloat.params.look.adjust.subject.brightness)
            assertEquals(42, loadedFloat.params.look.subject.vignetteProtection)
            assertEquals(42, loadedFloat.params.look.subject.blurProtection)

            // 3. Missing keys load cleanly as neutral
            File(proj.folder, "params.json").writeText("""{"schemaVersion": 1, "look": {}}""")
            val loadedEmpty = checkNotNull(repo.loadProject(proj.id))
            assertEquals(Look.NEUTRAL, loadedEmpty.params.look)
        } finally {
            repo.deleteProject(proj.id)
        }
    }

    @Test
    fun `stored Default Look migrates legacy Look JSON and round-trips new multi-target Look`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = SettingsRepository(context)
        try {
            // Decode legacy look JSON as stored by older SettingsRepository and persist via AppJson
            val legacyDefaultLookJson = """
                {
                  "vignette": {"strength": 70, "size": 55},
                  "blur": {"amount": 30, "linked": false},
                  "adjust": {"contrast": 20, "warmth": -15},
                  "subject": {
                    "protectVignette": true,
                    "protection": 55,
                    "bgBrightness": -0.5,
                    "bgSaturation": -40,
                    "subjectBrightness": 18
                  }
                }
            """.trimIndent()
            val migrated = AppJson.decodeFromString(Look.serializer(), legacyDefaultLookJson)
            assertEquals(20, migrated.adjust.image.contrast)
            assertEquals(-15, migrated.adjust.image.warmth)
            assertEquals(18, migrated.adjust.subject.brightness)
            assertEquals(-50, migrated.adjust.background.brightness)
            assertEquals(-40, migrated.adjust.background.saturation)
            assertEquals(55, migrated.subject.vignetteProtection)
            assertEquals(55, migrated.subject.blurProtection)

            settingsRepo.setDefaultLook("Migrated", migrated)
            val loadedDefault = settingsRepo.currentSettings().defaultLook
            assertEquals(migrated, loadedDefault)

            // Full round-trip of all 3 targets and independent protections
            val rich = Look(
                vignette = VignetteParams(strength = 45, size = 62),
                blur = BlurParams(amount = 22, linked = false, size = 35, feather = 70),
                adjust = AdjustParams(
                    image = ToneAdjust(brightness = 10, contrast = -20, shadows = 30, highlights = -40, saturation = 50, warmth = -60),
                    subject = ToneAdjust(brightness = -12, contrast = 24, shadows = -36, highlights = 48, saturation = -15, warmth = 35),
                    background = ToneAdjust(brightness = -80, contrast = 15, shadows = 25, highlights = -10, saturation = -90, warmth = 18)
                ),
                subject = SubjectParams(
                    protectVignette = true,
                    protectBlur = true,
                    vignetteProtection = 33,
                    blurProtection = 88,
                    edgeSoftness = 42,
                    bgFillColorArgb = 0xFF112233L,
                    edgeShift = -14,
                    edgeCleanup = 77
                )
            )
            val richParams = EditParams(look = rich, myEditLook = rich)
            val encoded = AppJson.encodeToString(EditParams.serializer(), richParams)
            val decoded = AppJson.decodeFromString(EditParams.serializer(), encoded)
            assertEquals(richParams, decoded)
        } finally {
            settingsRepo.resetDefaultLookToNone()
        }
    }
}
