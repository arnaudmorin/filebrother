package fr.filebrother.ui.lock

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import fr.filebrother.security.AppLock
import fr.filebrother.ui.common.Mascot

/** Covers the whole app (and swallows touches) until the user authenticates. */
@Composable
fun LockScreen(lock: AppLock) {
    val activity = LocalContext.current as FragmentActivity
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var prompting by remember { mutableStateOf(false) }

    fun ask() {
        if (prompting) return
        prompting = true
        lock.authenticate(activity, "Unlock FileBrother") { prompting = false }
    }

    // Ask once, as soon as the screen is in front. After a cancel the button retries;
    // re-asking on every resume would loop, since the PIN screen pauses the activity.
    LaunchedEffect(Unit) { lifecycle.withResumed { ask() } }
    BackHandler { activity.finish() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Mascot(144.dp)
            Text("FileBrother is locked", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Button(onClick = ::ask, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                Icon(Icons.Rounded.Fingerprint, null, Modifier.size(ButtonDefaults.IconSize))
                Text("Unlock", Modifier.padding(start = ButtonDefaults.IconSpacing))
            }
        }
    }
}
