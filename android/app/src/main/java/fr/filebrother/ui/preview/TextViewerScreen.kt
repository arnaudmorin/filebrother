package fr.filebrother.ui.preview

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.WrapText
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.filebrother.FileBrotherApp
import fr.filebrother.data.AppState
import fr.filebrother.data.net.Entry
import fr.filebrother.data.net.baseName
import fr.filebrother.ui.common.formatSize
import fr.filebrother.ui.setup.friendly
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

private const val MAX_PREVIEW = 256 * 1024

@Composable
fun TextViewerScreen(app: FileBrotherApp, path: String, size: Long, mtime: Long, onBack: () -> Unit) {
    val api = (app.session.state.collectAsStateWithLifecycle().value as? AppState.Ready)?.api
    val entry = Entry(baseName(path), false, size, mtime, "text/plain")
    var text by remember { mutableStateOf<String?>(null) }
    var truncated by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var wrap by remember { mutableStateOf(true) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val actions = remember(api) { PreviewActions(context, api) }

    LaunchedEffect(path) {
        try {
            val (bytes, cut) = api!!.head(path, MAX_PREVIEW)
            text = decodeLenient(bytes)
            truncated = cut
        } catch (e: Exception) {
            error = e.friendly()
        }
    }

    Scaffold(
        topBar = {
            PreviewTopBar(
                title = entry.name,
                subtitle = formatSize(size),
                onBack = onBack,
                onDownload = { actions.download(path, entry) },
                onShare = { scope.launch { actions.share(path, entry) } },
                onOpenWith = { scope.launch { actions.openWith(path, entry) } },
            )
        },
        floatingActionButton = {
            SmallFloatingActionButton(onClick = { wrap = !wrap }) { Icon(Icons.AutoMirrored.Rounded.WrapText, "Toggle wrapping") }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                error != null -> Text(error!!, modifier = Modifier.align(Alignment.Center).padding(24.dp))
                text == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    if (truncated) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                        ) {
                            Text(
                                "Showing the first ${MAX_PREVIEW / 1024} KB. Use “Open with” to see everything.",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                    SelectionContainer {
                        Text(
                            text!!,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            softWrap = wrap,
                            modifier = Modifier
                                .then(if (wrap) Modifier.fillMaxWidth() else Modifier.horizontalScroll(rememberScrollState()))
                                .padding(16.dp),
                        )
                    }
                }
            }
        }
    }
}

/** UTF-8 with replacement characters, falling back to Latin-1 for clearly non-UTF-8 files. */
private fun decodeLenient(bytes: ByteArray): String {
    val utf8 = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
        .decode(ByteBuffer.wrap(bytes)).toString()
    val bad = utf8.count { it == '�' }
    return if (bad > 8 && bad > utf8.length / 200) String(bytes, Charsets.ISO_8859_1) else utf8
}
