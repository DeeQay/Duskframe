package com.example

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.ui.EditorViewModel
import com.example.ui.HomeViewModel
import com.example.ui.SettingsViewModel
import com.example.ui.screens.EditorScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.VignetteWallTheme
import kotlinx.serialization.Serializable

@Serializable
data object RouteHome

@Serializable
data class RouteEditor(val projectId: String)

@Serializable
data object RouteSettings

class MainActivity : ComponentActivity() {

    private val homeViewModel: HomeViewModel by viewModels {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                HomeViewModel(application) as T
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingShareIntent(intent)

        setContent {
            VignetteWallTheme {
                val navController = rememberNavController()

                LaunchedEffect(Unit) {
                    homeViewModel.openProjectEvent.collect { projectId ->
                        navController.navigate(RouteEditor(projectId))
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = RouteHome
                ) {
                    composable<RouteHome> {
                        HomeScreen(
                            viewModel = homeViewModel,
                            onOpenProject = { id ->
                                navController.navigate(RouteEditor(id))
                            },
                            onOpenSettings = {
                                navController.navigate(RouteSettings)
                            }
                        )
                    }
                    composable<RouteEditor> {
                        val editorVm: EditorViewModel = viewModel(
                            factory = object : ViewModelProvider.Factory {
                                @Suppress("UNCHECKED_CAST")
                                override fun <T : ViewModel> create(
                                    modelClass: Class<T>,
                                    extras: CreationExtras
                                ): T = EditorViewModel(application, extras.createSavedStateHandle()) as T
                            }
                        )
                        EditorScreen(
                            onBack = { navController.popBackStack() },
                            viewModel = editorVm
                        )
                    }
                    composable<RouteSettings> {
                        val settingsVm: SettingsViewModel = viewModel(
                            factory = object : ViewModelProvider.Factory {
                                @Suppress("UNCHECKED_CAST")
                                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                                    SettingsViewModel(application) as T
                            }
                        )
                        SettingsScreen(
                            onBack = { navController.popBackStack() },
                            onOpenProject = { id ->
                                navController.navigate(RouteEditor(id))
                            },
                            viewModel = settingsVm
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_VIEW) return
        val extraUri: Uri? = if (action == Intent.ACTION_SEND) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
        } else {
            intent.data
        }
        val uri: Uri? = extraUri ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        if (uri != null) {
            val mimeType = intent.type
            // Clear action so configuration changes don't re-import the same share intent
            intent.action = null
            if (mimeType?.startsWith("image/") == true) {
                homeViewModel.importFromUri(uri)
            } else {
                homeViewModel.importSharedUri(uri)
            }
        }
    }
}
