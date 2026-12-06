package com.laplacereader.android

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.laplacereader.android.app.AppContainer
import com.laplacereader.android.app.AppNavigation
import com.laplacereader.android.designsystem.LaPlaceTheme
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.android.designsystem.rememberToastController
import com.laplacereader.android.ui.reader.VolumeKeyDirection
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Single-Activity edge-to-edge host for LaPlace Reader Android (`LaPlace Reader`).
 *
 * Responsibilities:
 * - Edge-to-edge transparent system bars with dynamic Light / Dark / OLED / E-Ink theming
 * - Volume-key hardware page turning forwarded cleanly into [ReaderScreen] when enabled
 * - Suite deep-link launch (`laplace-reader://`) and direct external e-book opening via
 *   `ACTION_VIEW` / `ACTION_SEND` (`onCreate` + `onNewIntent`)
 */
class MainActivity : ComponentActivity() {

    private val container: AppContainer
        get() = (application as LaPlaceApplication).container

    private val volumeKeyEvents = MutableSharedFlow<VolumeKeyDirection>(extraBufferCapacity = 8)
    private val incomingBookUris = MutableSharedFlow<Uri>(replay = 1, extraBufferCapacity = 8)

    @Volatile
    private var isReaderActive: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        dispatchIncomingBookIntent(intent)

        setContent {
            val appearance by container.preferences.appearance.collectAsState()
            val toastController = rememberToastController()

            LaPlaceTheme(appearance = appearance) {
                CompositionLocalProvider(LocalToastController provides toastController) {
                    AppNavigation(
                        container = container,
                        volumeKeyEvents = volumeKeyEvents.asSharedFlow(),
                        incomingBookUris = incomingBookUris.asSharedFlow(),
                        onReaderActiveChanged = { active ->
                            isReaderActive = active
                        }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchIncomingBookIntent(intent)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isReaderActive && container.preferences.reading.value.volumeKeyTurnPage) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        volumeKeyEvents.tryEmit(VolumeKeyDirection.PREVIOUS)
                    }
                    return true
                }

                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        volumeKeyEvents.tryEmit(VolumeKeyDirection.NEXT)
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun dispatchIncomingBookIntent(intent: Intent?) {
        if (intent == null) return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data ?: extractFirstClipUri(intent)
            Intent.ACTION_SEND -> extractSendStreamUri(intent) ?: extractFirstClipUri(intent)
            else -> null
        }
        // Suite deep-link (`laplace-reader://`) brings Reader to foreground cleanly without triggering book import.
        if (uri != null && !uri.scheme.equals(SUITE_DEEP_LINK_SCHEME, ignoreCase = true)) {
            incomingBookUris.tryEmit(uri)
        }
    }

    companion object {
        private const val SUITE_DEEP_LINK_SCHEME = "laplace-reader"
    }

    private fun extractSendStreamUri(intent: Intent): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }

    private fun extractFirstClipUri(intent: Intent): Uri? {
        val clip = intent.clipData ?: return null
        if (clip.itemCount <= 0) return null
        return clip.getItemAt(0)?.uri
    }
}
