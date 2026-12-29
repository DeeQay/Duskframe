package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.ExportFormat
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.AspectMode
import com.example.model.Look
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.EditorViewModel
import com.example.ui.components.MaskOverlayAlphaKey
import com.example.ui.screens.ApplyAlphaKey
import com.example.ui.screens.EditorScreen
import com.example.ui.screens.HasContrastBackdropKey
import com.example.vision.MaskRefiner
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class Round3Phase7CollapsiblePanelTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() = resetAppState()

    @After
    fun tearDown() = resetAppState()

    private fun resetAppState() {
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            SettingsRepository(ctx).apply {
                resetDefaultLookToNone()
                setAutoLookOnImport(true)
                setSmartCrop(false)
                setExportFormat(ExportFormat.JPEG_95)
                setHaptics(false)
            }
            ProjectRepository(ctx).apply {
                deleteAllProjects()
                loadUserPresets().forEach { deleteUserPreset(it.id) }
            }
        }
    }

    private fun createMaskedProject(): String {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        return runBlocking {
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(400, 500)
            val proj = try {
                repo.createProjectFromBitmap(bmp, Look.NEUTRAL, "builtin_none")
            } finally {
                bmp.recycle()
            }
            val conf = FloatArray(100 * 125) { idx ->
                val x = idx % 100
                val y = idx / 100
                if (x in 25..75 && y in 25..95) 1f else 0f
            }
            val confBmp = MaskRefiner.confidenceToGrayscaleBitmap(conf, 100, 125)
            FileOutputStream(File(proj.folder, "mask_raw.png")).use {
                confBmp.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            confBmp.recycle()
            repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = true))
            proj.id
        }
    }

    private fun waitForEditorReady(vm: EditorViewModel): EditorScreenState.Ready {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            val cur = vm.screenState.value
            if (cur is EditorScreenState.Error) throw AssertionError(cur.message)
            cur is EditorScreenState.Ready
        }
        return vm.screenState.value as EditorScreenState.Ready
    }

    private fun handleState(): String =
        composeRule.onNodeWithTag("sheet_drag_handle").fetchSemanticsNode()
            .config[SemanticsProperties.StateDescription]

    private fun panelTopPx(): Float =
        composeRule.onNodeWithTag("editor_control_panel").fetchSemanticsNode().boundsInRoot.top

    private fun rootBounds() =
        composeRule.onAllNodes(isRoot()).fetchSemanticsNodes().first().boundsInRoot

    private fun frameBounds() =
        composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode().boundsInRoot

    private fun triggerCustomAction(label: String) {
        val actions = composeRule.onNodeWithTag("sheet_drag_handle")
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
        composeRule.runOnUiThread {
            assertTrue("Expected custom action '$label' to return true", actions.first { it.label == label }.action())
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `anchors, drag handle and tab row dragging, tab tap from collapsed, and horizontal slider isolation`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createMaskedProject()
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        val root = rootBounds()
        val expectedExpandedTopY = root.height * 0.45f

        // Starts in Default
        assertEquals("Default", handleState())
        val defaultTopY = panelTopPx()
        assertTrue(defaultTopY > expectedExpandedTopY + 30f)

        // Drag handle UP -> settles exactly on Expanded (45% screen height +-1 px)
        composeRule.onNodeWithTag("sheet_drag_handle").performTouchInput {
            swipeUp(startY = centerY, endY = centerY - 260f, durationMillis = 150L)
        }
        composeRule.waitForIdle()
        assertEquals("Expanded", handleState())
        assertEquals(expectedExpandedTopY, panelTopPx(), 1.0f)

        // Drag via tab row slowly down past 50% toward Default -> settles on Default (no high-velocity fling)
        val deltaToDefault = defaultTopY - expectedExpandedTopY
        composeRule.onNodeWithTag("editor_tab_row").performTouchInput {
            down(center)
            moveBy(Offset(0f, 30f))
            moveBy(Offset(0f, deltaToDefault * 0.7f))
            advanceEventTime(300L)
            up()
        }
        composeRule.waitForIdle()
        assertEquals("Default", handleState())
        assertEquals(defaultTopY, panelTopPx(), 1.0f)

        // Small upward drag that shouldn't reach 50% snaps back cleanly to exact Default anchor
        composeRule.onNodeWithTag("sheet_drag_handle").performTouchInput {
            down(center)
            moveBy(Offset(0f, -20f))
            up()
        }
        composeRule.waitForIdle()
        assertEquals("Default", handleState())
        assertEquals(defaultTopY, panelTopPx(), 1.0f)

        // Horizontal drags on sliders NEVER move the sheet
        composeRule.onNodeWithTag("slider_zoom").performTouchInput {
            swipeRight()
            swipeLeft()
        }
        composeRule.waitForIdle()
        assertEquals("Default", handleState())
        assertEquals(defaultTopY, panelTopPx(), 1.0f)

        // Drag tab row DOWN -> settles on Collapsed; only drag handle and tab row visible
        composeRule.onNodeWithTag("editor_tab_row").performTouchInput {
            swipeDown(startY = centerY, endY = centerY + 320f, durationMillis = 150L)
        }
        composeRule.waitForIdle()
        assertEquals("Collapsed", handleState())
        val collapsedTopY = panelTopPx()
        assertTrue(collapsedTopY > defaultTopY + 100f)
        composeRule.onNodeWithTag("sheet_drag_handle").assertIsDisplayed()
        composeRule.onNodeWithTag("editor_tab_row").assertIsDisplayed()
        composeRule.onNodeWithTag("slider_zoom").assertIsNotDisplayed()

        // Tapping a tab while Collapsed opens Default on that tab
        composeRule.onNodeWithTag("tab_adjust").performClick()
        composeRule.waitForIdle()
        assertEquals("Default", handleState())
        assertEquals(defaultTopY, panelTopPx(), 1.0f)
        assertEquals(EditorTab.ADJUST, (vm.screenState.value as EditorScreenState.Ready).activeTab)
        composeRule.onNodeWithTag("slider_adj_brightness").assertIsDisplayed()
    }

    @Test
    fun `continuous offset-driven image transition, apply fade, top-left contrast backdrops, and accessibility actions`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createMaskedProject()
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        val root = rootBounds()
        val expectedExpandedTopY = root.height * 0.45f
        val defaultTopY = panelTopPx()
        val centeredFrame = frameBounds()
        val origAspect = centeredFrame.width / centeredFrame.height

        // In Default, Apply is visible and enabled, and top-left buttons have no contrast backdrop
        assertEquals(1f, composeRule.onNodeWithTag("btn_apply").fetchSemanticsNode().config[ApplyAlphaKey], 1e-3f)
        composeRule.onNodeWithTag("btn_apply").assertIsEnabled()
        assertFalse(composeRule.onNodeWithTag("btn_editor_back").fetchSemanticsNode().config[HasContrastBackdropKey])

        // Mid-drag (~50% between Default and Expanded) updates image bounds and Apply alpha BEFORE release
        val dragHalf = -(defaultTopY - expectedExpandedTopY) * 0.5f
        var midTop = 0f
        var midApplyAlpha = 0f
        composeRule.onNodeWithTag("sheet_drag_handle").performTouchInput {
            down(center)
            moveBy(Offset(0f, -25f))
            moveBy(Offset(0f, dragHalf))
        }
        composeRule.waitForIdle()
        midTop = frameBounds().top
        midApplyAlpha = composeRule.onNodeWithTag("btn_apply").fetchSemanticsNode().config[ApplyAlphaKey]
        assertTrue("Expected intermediate frame top < centeredTop ($midTop < ${centeredFrame.top})", midTop < centeredFrame.top - 5f)
        assertTrue("Expected intermediate frame top > root.top ($midTop > ${root.top + 5f})", midTop > root.top + 5f)
        assertTrue("Expected Apply alpha between 0.1 and 0.9 during mid-drag, was $midApplyAlpha", midApplyAlpha in 0.1f..0.9f)

        composeRule.onNodeWithTag("sheet_drag_handle").performTouchInput { up() }
        composeRule.waitForIdle()

        // Accessibility actions Expand -> Expanded, Collapse -> Default -> Collapsed
        if (handleState() == "Expanded") {
            triggerCustomAction("Collapse")
            assertEquals("Default", handleState())
        }
        triggerCustomAction("Expand")
        composeRule.waitForIdle()
        assertEquals("Expanded", handleState())
        assertEquals(expectedExpandedTopY, panelTopPx(), 1.0f)

        // Expanded: Apply alpha == 0 and not enabled/clickable
        assertEquals(0f, composeRule.onNodeWithTag("btn_apply").fetchSemanticsNode().config[ApplyAlphaKey], 1e-3f)
        composeRule.onNodeWithTag("btn_apply").assertIsNotEnabled()

        // Expanded: portrait image sits top-right touching app content top, right edge, and panel top, uncropped
        val expandedFrame = frameBounds()
        assertEquals(root.top, expandedFrame.top, 1.5f)
        assertEquals(root.right, expandedFrame.right, 1.5f)
        assertEquals(panelTopPx(), expandedFrame.bottom, 1.5f)
        assertTrue("Frame must remain uncropped (aspect preserved)", abs((expandedFrame.width / expandedFrame.height) - origAspect) < 0.03f)

        // Switch to 4:5 crop so top-right image overlaps right-most top-left buttons (overflow, fullscreen, redo) while Back stays clear -> contrast backdrop activates selectively
        vm.setAspectMode(AspectMode.RATIO_4_5)
        composeRule.waitForIdle()
        val overflowBackdrop = composeRule.onNodeWithTag("btn_editor_overflow").fetchSemanticsNode().config[HasContrastBackdropKey]
        val fullscreenBackdrop = composeRule.onNodeWithTag("btn_fullscreen").fetchSemanticsNode().config[HasContrastBackdropKey]
        val backBackdrop = composeRule.onNodeWithTag("btn_editor_back").fetchSemanticsNode().config[HasContrastBackdropKey]
        assertTrue("Overlapping overflow button should have dark backdrop", overflowBackdrop)
        assertTrue("Overlapping fullscreen button should have dark backdrop", fullscreenBackdrop)
        assertFalse("Non-overlapping back button should not have backdrop", backBackdrop)

        // Accessibility Collapse steps Expanded -> Default -> Collapsed
        triggerCustomAction("Collapse")
        assertEquals("Default", handleState())
        assertEquals(defaultTopY, panelTopPx(), 1.0f)
        triggerCustomAction("Collapse")
        assertEquals("Collapsed", handleState())
        composeRule.onNodeWithTag("slider_zoom").assertIsNotDisplayed()
        triggerCustomAction("Expand")
        assertEquals("Default", handleState())
        assertEquals(defaultTopY, panelTopPx(), 1.0f)
    }

    @Test
    fun `gesture hit areas follow live image bounds in Collapsed and Expanded, and predictive back handles cancel vs commit`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createMaskedProject()
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))
        lateinit var backDispatcher: OnBackPressedDispatcher
        var onBackCount = 0

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            // Simulate NavHost outer back handler beneath EditorScreen
            BackHandler(enabled = true) { onBackCount++ }
            EditorScreen(onBack = { onBackCount++ }, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.mainClock.advanceTimeByFrame()

        val root = rootBounds()
        val defaultTopY = panelTopPx()
        val defaultFrame = frameBounds()

        // 1. Expand via accessibility action -> Zoom crop inside moved top-right frame + Compare hold beside it + Mask hold on Adjust
        triggerCustomAction("Expand")
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("Expanded", handleState())
        val expandedFrame = frameBounds()
        assertTrue(expandedFrame.left > defaultFrame.left + 20f)

        // Crop pan inside expanded top-right frame works
        vm.setZoomLive(1.8f)
        vm.commitGesture("zoom_setup", touchedGeometry = true)
        composeRule.mainClock.advanceTimeByFrame()
        val panBefore = (vm.screenState.value as EditorScreenState.Ready).params.geometry.panX
        composeRule.onNodeWithTag("editor_preview_frame").performTouchInput {
            down(center)
            moveBy(Offset(-30f, 0f))
            up()
        }
        composeRule.mainClock.advanceTimeByFrame()
        val panAfter = (vm.screenState.value as EditorScreenState.Ready).params.geometry.panX
        assertTrue("Expected crop pan inside expanded frame ($panBefore -> $panAfter)", panAfter != panBefore)

        // Compare hold to the LEFT of expanded top-right frame works
        val bgBoundsExp = composeRule.onNodeWithTag("preview_background_compare").fetchSemanticsNode().boundsInRoot
        val outsideLeftExp = Offset((expandedFrame.left - bgBoundsExp.left) * 0.4f, bgBoundsExp.height * 0.6f)
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput { down(outsideLeftExp) }
        composeRule.mainClock.advanceTimeBy(280)
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.onNodeWithTag("preview_original_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput { up() }
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.mainClock.advanceTimeBy(50)
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.onNodeWithTag("preview_original_badge").assertDoesNotExist()

        // Adjust mask hold inside expanded frame works
        composeRule.onNodeWithTag("tab_adjust").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("editor_preview_frame").performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(50)
        assertEquals(1f, composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode().config[MaskOverlayAlphaKey], 1e-4f)
        composeRule.onNodeWithTag("editor_preview_frame").performTouchInput { up() }
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.mainClock.advanceTimeBy(50)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0f, composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode().config[MaskOverlayAlphaKey], 1e-4f)

        // 2. Predictive back from Expanded:
        //    progress = 0.5 -> panel and image move halfway toward Default; cancel -> returns cleanly to Expanded
        val expectedExpandedTopY = root.height * 0.45f
        backDispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
        backDispatcher.dispatchOnBackProgressed(BackEventCompat(20f, 0f, 0.5f, BackEventCompat.EDGE_LEFT))
        composeRule.mainClock.advanceTimeByFrame()
        val halfPanelTop = panelTopPx()
        val halfFrameTop = frameBounds().top
        assertTrue("Expected predictive back 0.5f to lower panel halfway ($halfPanelTop)", halfPanelTop in (expectedExpandedTopY + 10f)..(defaultTopY - 10f))
        assertTrue("Expected image top to follow predictive back ($halfFrameTop)", halfFrameTop > root.top + 5f)

        backDispatcher.dispatchOnBackCancelled()
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("Expanded", handleState())
        assertEquals(expectedExpandedTopY, panelTopPx(), 1.0f)
        assertEquals(root.top, frameBounds().top, 1.5f)
        assertEquals(0, onBackCount)

        // Complete predictive back from Expanded -> settles on Default (does NOT pop Editor)
        backDispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
        backDispatcher.dispatchOnBackProgressed(BackEventCompat(30f, 0f, 1.0f, BackEventCompat.EDGE_LEFT))
        backDispatcher.onBackPressed()
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("Default", handleState())
        assertEquals(defaultTopY, panelTopPx(), 1.0f)
        assertEquals(0, onBackCount)

        // 3. Collapse -> image grows into freed space; Adjust mask hold works in Collapsed bottom half of taller image
        triggerCustomAction("Collapse")
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("Collapsed", handleState())
        val collapsedFrame = frameBounds()
        assertTrue("Collapsed image should grow taller (${collapsedFrame.height} > ${defaultFrame.height})", collapsedFrame.height > defaultFrame.height + 50f)

        // Touch near the bottom of the taller collapsed image (area that was previously behind the panel!)
        composeRule.onNodeWithTag("editor_preview_frame").performTouchInput {
            down(Offset(centerX, height - 20f))
        }
        composeRule.mainClock.advanceTimeBy(50)
        assertEquals(1f, composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode().config[MaskOverlayAlphaKey], 1e-4f)
        composeRule.onNodeWithTag("editor_preview_frame").performTouchInput { up() }
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.mainClock.advanceTimeBy(50)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0f, composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode().config[MaskOverlayAlphaKey], 1e-4f)

        // In Collapsed (or Default), BackHandler is NOT intercepted by panel -> existing onBack fires
        backDispatcher.onBackPressed()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals(1, onBackCount)
    }
}
