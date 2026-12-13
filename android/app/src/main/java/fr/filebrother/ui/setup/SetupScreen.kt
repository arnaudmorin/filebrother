package fr.filebrother.ui.setup

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import fr.filebrother.data.AppState
import fr.filebrother.data.Session
import fr.filebrother.data.net.ApiException
import fr.filebrother.data.net.ServerCert
import fr.filebrother.data.net.findPinMismatch
import fr.filebrother.data.net.probeCertificate
import fr.filebrother.ui.common.FingerprintChips
import fr.filebrother.ui.common.Mascot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

/** "nas.local" -> "https://nas.local:8080"; keeps explicit schemes/ports. */
fun normalizeUrl(input: String): String? {
    var s = input.trim().trimEnd('/')
    if (s.isEmpty()) return null
    val hadScheme = s.contains("://")
    if (!hadScheme) s = "https://$s"
    if (s.startsWith("http://")) s = "https://" + s.removePrefix("http://")
    val url = s.toHttpUrlOrNull() ?: return null
    val hostPart = s.removePrefix("https://").substringBefore('/')
    val hasPort = hostPart.substringAfterLast(']').contains(':')
    val port = if (hasPort) url.port else 8080
    return url.newBuilder().port(port).build().toString().trimEnd('/')
}

fun Throwable.friendly(): String = when {
    findPinMismatch() != null -> "The server's certificate changed since you trusted it."
    this is ApiException && code == 401 -> "Wrong password."
    this is ApiException && code == 429 -> "Too many attempts. Wait a little and try again."
    this is ApiException -> message ?: "Server error"
    this is java.net.UnknownHostException -> "Can't find that server. Check the address."
    this is java.net.ConnectException -> "Can't reach the server. Is it running, and is the port right?"
    this is java.net.SocketTimeoutException -> "The server took too long to answer."
    this is javax.net.ssl.SSLException -> "Secure connection failed: ${message ?: "TLS error"}"
    this is IOException -> message ?: "Network error"
    else -> message ?: javaClass.simpleName
}

@Composable
fun SetupScreen(session: Session, knownUrl: String?, knownPin: String?) {
    val scope = rememberCoroutineScope()
    var url by rememberSaveable { mutableStateOf(knownUrl ?: "") }
    var password by rememberSaveable { mutableStateOf("") }
    var showPw by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var cert by remember { mutableStateOf<Pair<String, ServerCert>?>(null) }
    val returning = knownUrl != null && knownPin != null

    fun login(u: String, pin: String) {
        busy = true; error = null
        scope.launch {
            try {
                session.login(u, pin, password)
            } catch (e: Exception) {
                error = e.friendly()
                cert = null
            } finally {
                busy = false
            }
        }
    }

    fun connect() {
        if (returning) return login(knownUrl!!, knownPin!!)
        val u = normalizeUrl(url) ?: run { error = "That address doesn't look right."; return }
        if (password.isEmpty()) { error = "Enter the server password."; return }
        busy = true; error = null
        scope.launch {
            try {
                val c = withContext(Dispatchers.IO) { probeCertificate(u) }
                url = u
                cert = u to c
            } catch (e: Exception) {
                error = e.friendly()
            } finally {
                busy = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(32.dp))
        Mascot()
        Spacer(Modifier.height(20.dp))
        Text(
            if (returning) "Welcome back!" else "Hello there!",
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(
            if (returning) "Enter the password again to reconnect to your server."
            else "Let's connect to your FileBrother server.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
        Spacer(Modifier.height(28.dp))

        AnimatedContent(
            targetState = cert,
            transitionSpec = { (fadeIn() + slideInVertically { it / 6 }) togetherWith fadeOut() },
            label = "setup-step",
            modifier = Modifier.widthIn(max = 480.dp),
        ) { c ->
            if (c == null) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (returning) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Dns, null)
                                Text(knownUrl!!, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 12.dp))
                            }
                        }
                    } else {
                        OutlinedTextField(
                            value = url,
                            onValueChange = { url = it; error = null },
                            label = { Text("Server address") },
                            placeholder = { Text("myhome.example.org:8080") },
                            leadingIcon = { Icon(Icons.Rounded.Dns, null) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it; error = null },
                        label = { Text("Password") },
                        leadingIcon = { Icon(Icons.Rounded.Key, null) },
                        trailingIcon = {
                            IconButton(onClick = { showPw = !showPw }) {
                                Icon(if (showPw) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, "Show password")
                            }
                        },
                        visualTransformation = if (showPw) VisualTransformation.None else PasswordVisualTransformation(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { if (!busy) connect() }),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ErrorText(error)
                    Button(
                        onClick = ::connect,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                    ) {
                        if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = MaterialTheme.colorScheme.onPrimary)
                        else Text("Connect", style = MaterialTheme.typography.titleMedium)
                    }
                    if (returning) {
                        TextButton(onClick = { session.startOver() }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                            Text("Use a different server")
                        }
                    }
                }
            } else {
                CertCard(
                    cert = c.second,
                    url = c.first,
                    busy = busy,
                    error = error,
                    onTrust = { login(c.first, c.second.sha256) },
                    onCancel = { cert = null },
                )
            }
        }
    }
}

@Composable
private fun ErrorText(error: String?) {
    AnimatedVisibility(error != null) {
        Text(
            error ?: "",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun CertCard(
    cert: ServerCert,
    url: String,
    busy: Boolean,
    error: String?,
    onTrust: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            shape = MaterialTheme.shapes.large,
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Lock, null, tint = MaterialTheme.colorScheme.primary)
                    Text("Check the certificate", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 10.dp))
                }
                Text(
                    "Compare this fingerprint with the one printed by the server when it starts. " +
                        "If they match, your connection is private.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FingerprintChips(cert.sha256)
                Detail("Server", url)
                Detail("Issued to", cert.subject)
                Detail("Valid", "${cert.validFrom} – ${cert.validUntil}")
            }
        }
        ErrorText(error)
        Button(onClick = onTrust, enabled = !busy, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = MaterialTheme.colorScheme.onPrimary)
            else Text("Trust and connect", style = MaterialTheme.typography.titleMedium)
        }
        OutlinedButton(onClick = onCancel, enabled = !busy, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text("Back")
        }
    }
}

@Composable
private fun Detail(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun CertChangedScreen(session: Session, s: AppState.CertChanged) {
    val scope = rememberCoroutineScope()
    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        Icon(Icons.Rounded.WarningAmber, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(72.dp))
        Text("The server's certificate changed", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(
            "This is expected only if you regenerated the server certificate or moved the server. " +
                "Otherwise someone may be trying to intercept your connection: don't continue.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
            Column(Modifier.padding(20.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Trusted before", style = MaterialTheme.typography.labelLarge)
                FingerprintChips(s.oldPin)
                Spacer(Modifier.height(4.dp))
                Text("Presented now", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error)
                FingerprintChips(s.newPin)
            }
        }
        OutlinedButton(
            onClick = { scope.launch { session.trustNewCertificate(s.url, s.newPin) } },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text("I changed it, trust the new certificate") }
        Button(onClick = { scope.launch { session.load() } }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            Text("Try again later")
        }
    }
}
