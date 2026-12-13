package com.guoares.photoshow.system

import android.service.dreams.DreamService
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.guoares.photoshow.PhotoShowApp
import com.guoares.photoshow.ui.slideshow.SlideshowScreen
import com.guoares.photoshow.ui.slideshow.SlideshowViewModel
import com.guoares.photoshow.ui.theme.PhotoShowTheme

class PhotoShowDreamService :
    DreamService(),
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = true
        isFullscreen = true
        isScreenBright = true

        val decor = window.decorView
        decor.setViewTreeLifecycleOwner(this)
        decor.setViewTreeViewModelStoreOwner(this)
        decor.setViewTreeSavedStateRegistryOwner(this)

        val app = applicationContext as PhotoShowApp
        val vm = ViewModelProvider(
            this,
            ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        )[SlideshowViewModel::class.java]

        val composeView = ComposeView(this).apply {
            setContent {
                PhotoShowTheme {
                    val state by vm.uiState.collectAsState()
                    SlideshowScreen(
                        uiState = state,
                        imageLoader = app.container.imageLoader,
                        isDreamMode = true,
                        onPrev = vm::prevSlide,
                        onNext = vm::nextSlide,
                        onTogglePause = vm::togglePause,
                        onToggleMute = vm::toggleMute,
                        onToggleFavorite = vm::toggleFavoriteCurrent,
                        onExcludeCurrent = vm::excludeCurrent,
                        onReshuffle = vm::reshuffle,
                        onSyncNow = vm::syncAllNow,
                        onImageDimensions = vm::onImageDecodedDimensions,
                        onVideoEnded = vm::onVideoEnded,
                        onVideoError = vm::onVideoError,
                        onClearToast = vm::clearToast,
                        onWakeOverlayTap = vm::wakeTemporarilyFromNightOverlay,
                        onNavigateSources = { finish() },
                        onNavigateBrowser = { finish() },
                        onNavigateSettings = { finish() },
                        onExitDream = { finish() }
                    )
                }
            }
        }
        setContentView(composeView)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    override fun onDreamingStopped() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
        super.onDetachedFromWindow()
    }
}
