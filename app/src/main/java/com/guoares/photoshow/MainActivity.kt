package com.guoares.photoshow

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.guoares.photoshow.domain.model.NightSleepMode
import com.guoares.photoshow.ui.browser.FolderBrowserScreen
import com.guoares.photoshow.ui.settings.SettingsScreen
import com.guoares.photoshow.ui.slideshow.SlideshowScreen
import com.guoares.photoshow.ui.slideshow.SlideshowViewModel
import com.guoares.photoshow.ui.sources.SourcesScreen
import com.guoares.photoshow.ui.theme.PhotoShowTheme

class MainActivity : ComponentActivity() {

    private val slideshowViewModel: SlideshowViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyWakeFlagsFromIntent(intent)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val appContainer = (application as PhotoShowApp).container

        setContent {
            PhotoShowTheme {
                val navController = rememberNavController()
                val backStack by navController.currentBackStackEntryAsState()
                val currentRoute = backStack?.destination?.route ?: ROUTE_SLIDESHOW
                val uiState by slideshowViewModel.uiState.collectAsState()

                // Control immersive mode, keep-screen-on, and night brightness
                LaunchedEffect(
                    currentRoute,
                    uiState.settings.keepScreenOn,
                    uiState.isSleepTime,
                    uiState.settings.nightSleepMode
                ) {
                    val isSlideshow = currentRoute == ROUTE_SLIDESHOW
                    updateSystemBars(immersive = isSlideshow)

                    val lp = window.attributes
                    if (uiState.isSleepTime) {
                        when (uiState.settings.nightSleepMode) {
                            NightSleepMode.RELEASE_SCREEN_WAKE_ALARM -> {
                                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                            }
                            NightSleepMode.DIM_BLACK_OVERLAY -> {
                                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                                lp.screenBrightness = 0.01f
                            }
                        }
                    } else {
                        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                        if (uiState.settings.keepScreenOn && isSlideshow) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    }
                    window.attributes = lp
                }

                NavHost(
                    navController = navController,
                    startDestination = ROUTE_SLIDESHOW
                ) {
                    composable(ROUTE_SLIDESHOW) {
                        SlideshowScreen(
                            uiState = uiState,
                            imageLoader = appContainer.imageLoader,
                            onPrev = slideshowViewModel::prevSlide,
                            onNext = slideshowViewModel::nextSlide,
                            onTogglePause = slideshowViewModel::togglePause,
                            onToggleMute = slideshowViewModel::toggleMute,
                            onToggleFavorite = slideshowViewModel::toggleFavoriteCurrent,
                            onExcludeCurrent = slideshowViewModel::excludeCurrent,
                            onReshuffle = slideshowViewModel::reshuffle,
                            onSyncNow = slideshowViewModel::syncAllNow,
                            onImageDimensions = slideshowViewModel::onImageDecodedDimensions,
                            onVideoEnded = slideshowViewModel::onVideoEnded,
                            onVideoError = slideshowViewModel::onVideoError,
                            onClearToast = slideshowViewModel::clearToast,
                            onWakeOverlayTap = slideshowViewModel::wakeTemporarilyFromNightOverlay,
                            onNavigateSources = { navController.navigate(ROUTE_SOURCES) },
                            onNavigateBrowser = { navController.navigate("$ROUTE_BROWSER_BASE/default") },
                            onNavigateSettings = { navController.navigate(ROUTE_SETTINGS) },
                            onClearDateFilter = slideshowViewModel::clearDateFilter
                        )
                    }

                    composable(ROUTE_SOURCES) {
                        SourcesScreen(
                            onBack = { navController.popBackStack() },
                            onOpenBrowser = { srcId ->
                                navController.navigate("$ROUTE_BROWSER_BASE/$srcId")
                            }
                        )
                    }

                    composable(
                        route = "$ROUTE_BROWSER_BASE/{sourceId}",
                        arguments = listOf(navArgument("sourceId") { type = NavType.StringType })
                    ) { entry ->
                        val arg = entry.arguments?.getString("sourceId")
                        val initialId = if (arg == "default") null else arg
                        FolderBrowserScreen(
                            initialSourceId = initialId,
                            onBack = { navController.popBackStack() },
                            onPlayItem = { itemId ->
                                slideshowViewModel.jumpToItem(itemId)
                                navController.popBackStack(ROUTE_SLIDESHOW, inclusive = false)
                            }
                        )
                    }

                    composable(ROUTE_SETTINGS) {
                        SettingsScreen(
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyWakeFlagsFromIntent(intent)
    }

    private fun applyWakeFlagsFromIntent(intent: Intent?) {
        val waking = intent?.getBooleanExtra(EXTRA_WAKE_FROM_SLEEP, false) == true
        if (waking) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            } else {
                @Suppress("DEPRECATION")
                window.addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                )
            }
            slideshowViewModel.wakeTemporarilyFromNightOverlay()
        }
    }

    private fun updateSystemBars(immersive: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (immersive) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        or View.SYSTEM_UI_FLAG_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    )
            }
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
            }
        }
    }

    companion object {
        const val EXTRA_WAKE_FROM_SLEEP = "extra_wake_from_sleep"
        private const val ROUTE_SLIDESHOW = "slideshow"
        private const val ROUTE_SOURCES = "sources"
        private const val ROUTE_BROWSER_BASE = "browser"
        private const val ROUTE_SETTINGS = "settings"
    }
}
