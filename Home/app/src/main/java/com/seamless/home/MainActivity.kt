package com.seamless.home

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.seamless.home.ui.HomeScreen
import com.seamless.home.ui.theme.HomeTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: HomeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A tablet on a stand stays landscape (the manifest says so). A phone follows how it is held.
        if (resources.configuration.smallestScreenWidthDp < 600) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        }
        enableEdgeToEdge()
        // Dock behaviour: screen stays on, system bars hidden (swipe from the edge to show them).
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            HomeTheme { HomeScreen(vm) }
        }

        // Dim the backlight while the dock screen is showing, restore the user's level after.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.dock.collect { docked ->
                    window.attributes = window.attributes.also {
                        it.screenBrightness =
                            if (docked) DOCK_BRIGHTNESS else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    }
                }
            }
        }
    }

    /** Every touch pushes dock mode back. (Touches inside dialogs don't reach here; see VacuumDetail.) */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        vm.onUserActivity()
        return super.dispatchTouchEvent(ev)
    }

    override fun onStart() {
        super.onStart()
        vm.onStart()
    }

    override fun onStop() {
        vm.onStop()
        super.onStop()
    }

    private companion object {
        // 0 can switch the backlight fully off on some devices, so stay just above it.
        const val DOCK_BRIGHTNESS = 0.03f
    }
}
