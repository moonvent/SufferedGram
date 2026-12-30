package dev.tgclient.calls

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.MainActivity
import dev.tgclient.TgApplication
import dev.tgclient.appLanguageConfiguration
import dev.tgclient.settings.AccessibilityOptions
import dev.tgclient.ui.TgTheme

/** The screen of a call, in a task of its own. It shows over the lock screen, so nothing else may ever appear in it. */
class CallActivity : ComponentActivity() {
    private val graph get() = (application as TgApplication).graph

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        applyOverrideConfiguration(appLanguageConfiguration())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) graph.calls.open(intent)
        enableEdgeToEdge()
        setContent {
            val accessibility by graph.settings.accessibility.collectAsStateWithLifecycle()
            TgTheme(accessibility ?: AccessibilityOptions()) {
                Surface(Modifier.fillMaxSize()) { graph.calls.Screen(onMinimize = ::minimize, onClose = ::finish) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        graph.calls.open(intent)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val volume = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP
        return volume && graph.calls.silence() || super.onKeyDown(keyCode, event)
    }

    /** The call goes on in the bar at the top of the app, or in its notification while the phone is locked. */
    private fun minimize() {
        if (!getSystemService(KeyguardManager::class.java).isKeyguardLocked) startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
