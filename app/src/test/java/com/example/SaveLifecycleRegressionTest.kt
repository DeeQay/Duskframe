package com.example

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.example.data.ProjectRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.AdjustTarget
import com.example.model.BuiltInPresets
import com.example.model.Look
import com.example.ui.EditorScreenState
import com.example.ui.EditorViewModel
import com.example.ui.screens.EditorScreen
import com.example.ui.theme.VignetteWallTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SaveLifecycleRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private fun createProject(app: Application): String = runBlocking {
        val repo = ProjectRepository(app)
        val bmp = SyntheticPhotoGenerator.generateTestPhoto(120, 160)
        val proj = try {
            repo.createProjectFromBitmap(bmp, Look.NEUTRAL, BuiltInPresets.NONE.id)
        } finally {
            bmp.recycle()
        }
        repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = false))
        proj.id
    }

    private fun createVmInStore(
        app: Application,
        store: ViewModelStore,
        projectId: String
    ): EditorViewModel {
        return ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId))) as T
                }
            }
        ).get("editor", EditorViewModel::class.java)
    }

    private fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(15L)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for condition", predicate())
    }

    private fun waitForReady(vm: EditorViewModel) {
        waitUntil {
            val s = vm.screenState.value
            if (s is EditorScreenState.Error) throw AssertionError("Editor error: ${s.message}")
            s is EditorScreenState.Ready
        }
    }

    @Test
    fun `case 1 order - older autosave finishing after newer saveNow must not overwrite newer edit`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val projectId = createProject(app)
        val store = ViewModelStore()
        try {
            val vm = createVmInStore(app, store, projectId)
            waitForReady(vm)

            // 1. Commit edit brightness = 11 -> schedules 500ms autosave with 11.
            vm.setBrightnessLive(11, AdjustTarget.IMAGE)
            vm.commitGesture("adj_brightness_IMAGE", false)

            // 2. Make newer live edit brightness = 59 and trigger saveNow() immediately.
            vm.setBrightnessLive(59, AdjustTarget.IMAGE)
            vm.saveNow()
            waitUntil { vm.lastSaveJob?.isCompleted == true }

            assertEquals(
                "saveNow must persist the newer edit (59) immediately",
                59,
                runBlocking { repo.loadProject(projectId) }?.params?.look?.adjust?.image?.brightness
            )

            // 3. Advance past the 500ms autosave delay deterministically.
            // If saveNow() did not cancel autosaveJob or guard write ordering, the older
            // autosave (11) runs now and overwrites 59 on disk.
            shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
            Thread.sleep(50L)
            shadowOf(Looper.getMainLooper()).idle()
            waitUntil { vm.lastSaveJob?.isCompleted != false }

            val afterAutosave = runBlocking { repo.loadProject(projectId) }
            assertNotNull(afterAutosave)
            assertEquals(
                "Older autosave (11) must not overwrite newer saveNow (59)",
                59,
                afterAutosave!!.params.look.adjust.image.brightness
            )
        } finally {
            store.clear()
            runBlocking { repo.deleteProject(projectId) }
        }
    }

    @Test
    fun `case 2 leaving - saveNow queued off main thread survives immediate ViewModel clear`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val projectId = createProject(app)
        val store = ViewModelStore()
        try {
            val vm = createVmInStore(app, store, projectId)
            waitForReady(vm)

            vm.setBrightnessLive(59, AdjustTarget.IMAGE)
            vm.commitGesture("adj_brightness_IMAGE", false)

            // Call saveNow() from a background thread so Dispatchers.Main.immediate cannot
            // enter withContext(NonCancellable) synchronously before store.clear() runs.
            val caller = Thread { vm.saveNow() }
            caller.start()
            caller.join(5_000)

            // Clear ViewModel immediately (before draining Main looper).
            store.clear()

            // Now let Main and IO finish any queued work.
            shadowOf(Looper.getMainLooper()).idle()
            waitUntil { vm.lastSaveJob?.isCompleted != false }

            val reloaded = runBlocking { repo.loadProject(projectId) }
            assertNotNull(reloaded)
            assertEquals(
                "Edit must still be saved even when ViewModel is cleared right after saveNow()",
                59,
                reloaded!!.params.look.adjust.image.brightness
            )
        } finally {
            store.clear()
            runBlocking { repo.deleteProject(projectId) }
        }
    }

    @Test
    fun `case 2b leaving - edit survives ViewModel clear without explicit saveNow call`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val projectId = createProject(app)
        val store = ViewModelStore()
        try {
            val vm = createVmInStore(app, store, projectId)
            waitForReady(vm)

            // Simulate user editing then pressing system Back (onCleared without btn_editor_back / ON_STOP).
            vm.setBrightnessLive(44, AdjustTarget.IMAGE)
            store.clear()

            shadowOf(Looper.getMainLooper()).idle()
            waitUntil { vm.lastSaveJob?.isCompleted != false }

            val reloaded = runBlocking { repo.loadProject(projectId) }
            assertNotNull(reloaded)
            assertEquals(
                "Edit must be saved when ViewModel is cleared via onCleared()",
                44,
                reloaded!!.params.look.adjust.image.brightness
            )
        } finally {
            store.clear()
            runBlocking { repo.deleteProject(projectId) }
        }
    }

    @Test
    fun `case 3 background - ON_STOP saves immediately without waiting for 500ms autosave delay`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val projectId = createProject(app)
        val store = ViewModelStore()
        val lifecycleOwner = TestLifecycleOwner()
        try {
            lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
            val vm = createVmInStore(app, store, projectId)
            composeRule.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    VignetteWallTheme(forceDark = true) {
                        EditorScreen(onBack = {}, viewModel = vm)
                    }
                }
            }
            waitForReady(vm)

            vm.setBrightnessLive(73, AdjustTarget.IMAGE)
            vm.commitGesture("adj_brightness_IMAGE", false)

            // Do NOT advance main looper clock by 500ms. Fire ON_STOP immediately.
            composeRule.runOnUiThread {
                lifecycleOwner.registry.currentState = Lifecycle.State.CREATED
            }
            composeRule.waitForIdle()
            waitUntil { vm.lastSaveJob?.isCompleted == true }

            val reloaded = runBlocking { repo.loadProject(projectId) }
            assertNotNull(reloaded)
            assertEquals(
                "ON_STOP must persist edit right away without waiting for 500ms autosave delay",
                73,
                reloaded!!.params.look.adjust.image.brightness
            )
        } finally {
            store.clear()
            runBlocking { repo.deleteProject(projectId) }
        }
    }

    @Test
    fun `case 4 delete - late autosave and saveNow must not recreate a deleted project`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val projectId = createProject(app)
        val store = ViewModelStore()
        try {
            val vm = createVmInStore(app, store, projectId)
            waitForReady(vm)

            vm.setBrightnessLive(59, AdjustTarget.IMAGE)
            vm.commitGesture("adj_brightness_IMAGE", false)

            // Delete project before autosave fires and before saveNow runs.
            runBlocking { repo.deleteProject(projectId) }
            assertFalse(repo.projectFolder(projectId).exists())

            // Trigger both delayed autosave and immediate saveNow after deletion.
            vm.saveNow()
            shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
            waitUntil { vm.lastSaveJob?.isCompleted != false }

            assertFalse(
                "Late save must not recreate deleted project folder",
                repo.projectFolder(projectId).exists()
            )
            assertNull(
                "Deleted project must still fail to load after late save",
                runBlocking { repo.loadProject(projectId) }
            )
        } finally {
            store.clear()
            runBlocking { repo.deleteProject(projectId) }
        }
    }
}
