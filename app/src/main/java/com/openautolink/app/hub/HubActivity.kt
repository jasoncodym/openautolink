package com.openautolink.app.hub

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.openautolink.app.ui.theme.OpenAutoLinkTheme

/**
 * Fork addition: OAL Hub — a fullscreen home with Android Auto, Track, Surround capture and an app
 * grid one tap away. Registered for HOME so it can be picked as the car's home app where the
 * system allows it; also has its own launcher icon. Hides the system bars the same way OAL's
 * projection screen does (WindowInsetsController), so GM's bars are gone while it's in front.
 */
class HubActivity : ComponentActivity() {

    private val requestedPage = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestedPage.value = intent?.getStringExtra(EXTRA_PAGE)
        setContent {
            OpenAutoLinkTheme {
                HubRoot(requestedPage = requestedPage.value, onPageConsumed = { requestedPage.value = null })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Pressing Home while already home lands here; a page extra (e.g. from the capture service) switches pages.
        requestedPage.value = intent.getStringExtra(EXTRA_PAGE) ?: if (intent.hasCategory(Intent.CATEGORY_HOME)) "home" else null
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    companion object {
        const val EXTRA_PAGE = "page"
    }
}
