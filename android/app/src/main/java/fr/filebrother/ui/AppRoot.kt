package fr.filebrother.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import fr.filebrother.FileBrotherApp
import fr.filebrother.MainActivity
import fr.filebrother.data.AppState
import fr.filebrother.data.UiPrefs
import fr.filebrother.ui.browser.BrowserScreen
import fr.filebrother.ui.lock.LockScreen
import fr.filebrother.ui.preview.ImageViewerScreen
import fr.filebrother.ui.preview.PdfViewerScreen
import fr.filebrother.ui.preview.TextViewerScreen
import fr.filebrother.ui.settings.SettingsScreen
import fr.filebrother.ui.setup.CertChangedScreen
import fr.filebrother.ui.setup.SetupScreen
import fr.filebrother.ui.theme.FileBrotherTheme
import kotlinx.serialization.Serializable

@Serializable object BrowserRoute
@Serializable object SettingsRoute
@Serializable data class ImageRoute(val dir: String, val name: String)
@Serializable data class TextRoute(val path: String, val size: Long, val mtime: Long)
@Serializable data class PdfRoute(val path: String, val size: Long, val mtime: Long)

@Composable
fun AppRoot(app: FileBrotherApp) {
    val loadedUi by app.prefs.ui.collectAsStateWithLifecycle(initialValue = null)
    val ui = loadedUi ?: UiPrefs()
    val state by app.session.state.collectAsStateWithLifecycle()
    val locked by app.lock.locked.collectAsStateWithLifecycle()
    val lockAvailable by app.lock.available.collectAsStateWithLifecycle()
    val lockOn = ui.lock && lockAvailable
    // Nothing to protect before a server is set up.
    val showLock = loadedUi == null || (lockOn && locked && state !is AppState.Setup)

    val activity = LocalContext.current as? MainActivity
    LaunchedEffect(lockOn) { activity?.hideFromRecents(lockOn) }

    FileBrotherTheme(mode = ui.theme, dynamic = ui.dynamicColor) {
        // Surface sets the default content colour, so plain Text is readable in dark mode too.
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize()) {
                // The app stays composed under the lock screen, so a file picker or share
                // result that arrives while locked isn't lost.
                if (loadedUi != null) AnimatedContent(
                    targetState = state,
                    contentKey = { it::class },
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "app-state",
                ) { s ->
                    when (s) {
                        AppState.Loading -> Box(Modifier.fillMaxSize())
                        AppState.Setup -> SetupScreen(app.session, knownUrl = null, knownPin = null)
                        is AppState.Login -> SetupScreen(app.session, knownUrl = s.url, knownPin = s.pin)
                        is AppState.CertChanged -> CertChangedScreen(app.session, s)
                        is AppState.Ready -> MainNav(app, ui)
                    }
                }
                AnimatedVisibility(visible = showLock, enter = fadeIn(), exit = fadeOut()) {
                    if (loadedUi == null) Box(Modifier.fillMaxSize()) else LockScreen(app.lock)
                }
            }
        }
    }
}

@Composable
private fun MainNav(app: FileBrotherApp, ui: UiPrefs) {
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (MainActivity.needsNotificationPermission) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val nav = rememberNavController()
    NavHost(
        navController = nav,
        startDestination = BrowserRoute,
        enterTransition = { slideInHorizontally { it / 4 } + fadeIn() },
        exitTransition = { fadeOut() },
        popEnterTransition = { fadeIn() },
        popExitTransition = { slideOutHorizontally { it / 4 } + fadeOut() },
    ) {
        composable<BrowserRoute> {
            BrowserScreen(
                app = app,
                ui = ui,
                openImage = { dir, name -> nav.navigate(ImageRoute(dir, name)) },
                openText = { path, e -> nav.navigate(TextRoute(path, e.size, e.mtime)) },
                openPdf = { path, e -> nav.navigate(PdfRoute(path, e.size, e.mtime)) },
                openSettings = { nav.navigate(SettingsRoute) },
            )
        }
        composable<ImageRoute> {
            val r = it.toRoute<ImageRoute>()
            ImageViewerScreen(app, r.dir, r.name, onBack = { nav.popBackStack() })
        }
        composable<TextRoute> {
            val r = it.toRoute<TextRoute>()
            TextViewerScreen(app, r.path, r.size, r.mtime, onBack = { nav.popBackStack() })
        }
        composable<PdfRoute> {
            val r = it.toRoute<PdfRoute>()
            PdfViewerScreen(app, r.path, r.size, r.mtime, onBack = { nav.popBackStack() })
        }
        composable<SettingsRoute> {
            SettingsScreen(app, ui, onBack = { nav.popBackStack() })
        }
    }
}
