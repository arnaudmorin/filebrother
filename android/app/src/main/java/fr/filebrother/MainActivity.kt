package fr.filebrother

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import fr.filebrother.ui.AppRoot

// FragmentActivity rather than ComponentActivity: the fingerprint prompt needs it.
class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as FileBrotherApp
        lifecycleScope.launch { app.session.load() }
        if (savedInstanceState == null) handleShare(intent)
        setContent { AppRoot(app) }
    }

    override fun onStart() {
        super.onStart()
        (application as FileBrotherApp).lock.onForeground()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) (application as FileBrotherApp).lock.onBackground()
    }

    /** Hides the app's content from the recent-apps screen while the lock is on. */
    fun hideFromRecents(hide: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!hide)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /** "Share to FileBrother" from another app: remember the files until a folder is picked. */
    private fun handleShare(intent: Intent?) {
        val uris: List<Uri> = when (intent?.action) {
            Intent.ACTION_SEND ->
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) (application as FileBrotherApp).session.pendingShare.value = uris
    }

    companion object {
        val needsNotificationPermission = Build.VERSION.SDK_INT >= 33
    }
}
