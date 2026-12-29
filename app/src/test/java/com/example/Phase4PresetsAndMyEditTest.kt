package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.ProjectRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.AppJson
import com.example.model.BuiltInPresets
import com.example.model.Look
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.EditorViewModel
import com.example.ui.screens.EditorScreen
import com.example.ui.theme.VignetteWallTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class Phase4PresetsAndMyEditTest {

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

    private fun createTestProjectId(app: Application): String = runBlocking {
        val repo = ProjectRepository(app)
        repo.deleteAllProjects()
        val bmp = SyntheticPhotoGenerator.generateTestPhoto(240, 320)
        try {
            repo.createProjectFromBitmap(bmp, Look.CLASSIC_OVAL, BuiltInPresets.CLASSIC_OVAL.id).id
        } finally {
            bmp.recycle()
        }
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
    fun `opening Presets tab leaves EditParams byte-identical`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createTestProjectId(app)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            VignetteWallTheme(forceDark = true) {
                EditorScreen(onBack = {}, viewModel = vm)
            }
        }
        val beforeReady = waitForEditorReady(vm)
        val bytesBefore = AppJson.encodeToString(beforeReady.params).encodeToByteArray()

        composeRule.onNodeWithTag("tab_presets").performClick()
        composeRule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()

        val afterReady = vm.screenState.value as EditorScreenState.Ready
        assertEquals(EditorTab.PRESETS, afterReady.activeTab)
        val bytesAfter = AppJson.encodeToString(afterReady.params).encodeToByteArray()
        assertArrayEquals("Opening Presets tab must leave EditParams byte-identical", bytesBefore, bytesAfter)
    }

    @Test
    fun `manual edit then tap 3 presets then tap My edit restores the exact Look and persists across reopen`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createTestProjectId(app)

        val store1 = ViewModelStore()
        val vm1 = ViewModelProvider(
            store1,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                    return EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId))) as T
                }
            }
        ).get("vm1", EditorViewModel::class.java)

        composeRule.setContent {
            VignetteWallTheme(forceDark = true) {
                EditorScreen(onBack = {}, viewModel = vm1)
            }
        }
        waitForEditorReady(vm1)

        // Manual edit across Vignette + Adjust
        vm1.setVignetteStrengthLive(42)
        vm1.commitGesture("vig_strength", false)
        vm1.setBrightnessLive(35)
        vm1.commitGesture("adj_brightness", false)
        vm1.setWarmthLive(-25)
        vm1.commitGesture("adj_warmth", false)
        composeRule.waitForIdle()

        val editedState = vm1.screenState.value as EditorScreenState.Ready
        val exactManualLook = editedState.params.look
        assertEquals(exactManualLook, editedState.params.myEditLook)

        // Open Presets tab: verify "Classic Oval" shows two-line name + "Edited" badge without ellipsis
        composeRule.onNodeWithTag("tab_presets").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_card_my_edit").assertIsDisplayed()
        composeRule.onNodeWithTag("preset_card_${BuiltInPresets.CLASSIC_OVAL.id}").performScrollTo()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Classic Oval").assertIsDisplayed()
        val badgeNode = composeRule.onNodeWithTag(
            "preset_edited_badge_${BuiltInPresets.CLASSIC_OVAL.id}",
            useUnmergedTree = true
        )
            .assertIsDisplayed()
            .assertTextEquals("Edited")
            .fetchSemanticsNode()
        val textLayouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        composeRule.runOnUiThread {
            badgeNode.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult]
                .action?.invoke(textLayouts)
        }
        assertTrue(
            "Expected non-ellipsized Edited text layout (count=${textLayouts.size})",
            textLayouts.isNotEmpty() && !textLayouts.first().isLineEllipsized(0)
        )

        // Tap 3 presets in UI
        listOf(
            BuiltInPresets.SOFT_FADE,
            BuiltInPresets.SPOTLIGHT,
            BuiltInPresets.DREAMY
        ).forEach { preset ->
            composeRule.onNodeWithTag("presets_lazy_row")
                .performScrollToKey(preset.id)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("preset_card_${preset.id}").performClick()
            composeRule.waitForIdle()
            val cur = vm1.screenState.value as EditorScreenState.Ready
            assertEquals(preset.look, cur.params.look)
            assertEquals(exactManualLook, cur.params.myEditLook)
        }

        // Scroll back to first card "My edit" and tap it
        composeRule.onNodeWithTag("presets_lazy_row").performScrollToKey("__my_edit__")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_card_my_edit").performClick()
        composeRule.waitForIdle()

        val afterMyEdit = vm1.screenState.value as EditorScreenState.Ready
        assertEquals(exactManualLook, afterMyEdit.params.look)
        assertTrue(afterMyEdit.canUndo)

        // Undo takes 1 step back to Dreamy preset, Redo restores My edit again
        composeRule.onNodeWithTag("btn_undo").performClick()
        composeRule.waitForIdle()
        assertEquals(BuiltInPresets.DREAMY.look, (vm1.screenState.value as EditorScreenState.Ready).params.look)
        composeRule.onNodeWithTag("btn_redo").performClick()
        composeRule.waitForIdle()
        assertEquals(exactManualLook, (vm1.screenState.value as EditorScreenState.Ready).params.look)

        // Persist to params.json and reopen in a fresh EditorViewModel
        vm1.saveNow()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm1.lastSaveJob?.isCompleted != false
        }
        composeRule.waitForIdle()
        store1.clear()

        val store2 = ViewModelStore()
        try {
            val vm2 = ViewModelProvider(
                store2,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                        return EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId))) as T
                    }
                }
            ).get("vm2", EditorViewModel::class.java)

            runBlocking {
                kotlinx.coroutines.withTimeout(10_000L) {
                    while (vm2.screenState.value !is EditorScreenState.Ready) {
                        shadowOf(Looper.getMainLooper()).idle()
                        kotlinx.coroutines.delay(10L)
                    }
                }
            }
            val reopened = vm2.screenState.value as EditorScreenState.Ready
            assertNotNull(reopened.params.myEditLook)
            assertEquals(exactManualLook, reopened.params.myEditLook)
            assertEquals(exactManualLook, reopened.params.look)
        } finally {
            store2.clear()
        }
    }
}
