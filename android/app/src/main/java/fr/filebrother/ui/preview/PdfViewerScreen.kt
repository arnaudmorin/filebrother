package fr.filebrother.ui.preview

import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.filebrother.FileBrotherApp
import fr.filebrother.data.AppState
import fr.filebrother.data.net.Entry
import fr.filebrother.data.net.baseName
import fr.filebrother.transfer.CacheFiles
import fr.filebrother.ui.common.formatSize
import fr.filebrother.ui.setup.friendly
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** PDF preview using the platform PdfRenderer: no extra library needed. */
@Composable
fun PdfViewerScreen(app: FileBrotherApp, path: String, size: Long, mtime: Long, onBack: () -> Unit) {
    val api = (app.session.state.collectAsStateWithLifecycle().value as? AppState.Ready)?.api
    val entry = Entry(baseName(path), false, size, mtime, "application/pdf")
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val actions = remember(api) { PreviewActions(context, api) }
    var file by remember { mutableStateOf<File?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(path) {
        try {
            file = CacheFiles.fetch(context, api!!, path, entry) { progress = it }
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
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer)) {
            val f = file
            when {
                error != null -> Text(error!!, modifier = Modifier.align(Alignment.Center).padding(24.dp))
                f == null -> Column(Modifier.align(Alignment.Center).padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Fetching PDF…", style = MaterialTheme.typography.titleMedium)
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 16.dp))
                }
                else -> PdfPages(f)
            }
        }
    }
}

private class PdfDoc(file: File) {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    val renderer = PdfRenderer(fd)
    val lock = Mutex() // PdfRenderer allows one open page at a time
    fun close() { runCatching { renderer.close(); fd.close() } }
}

@Composable
private fun PdfPages(file: File) {
    var doc by remember { mutableStateOf<PdfDoc?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    DisposableEffect(file) {
        try { doc = PdfDoc(file) } catch (e: Exception) { error = "Can't open this PDF (${e.message})" }
        onDispose { doc?.close() }
    }
    val d = doc
    if (error != null) { Text(error!!, Modifier.padding(24.dp)); return }
    if (d == null) return
    val aspects = remember(d) {
        (0 until d.renderer.pageCount).map { i -> d.renderer.openPage(i).use { it.width.toFloat() / it.height } }
    }
    val listState = rememberLazyListState()
    val page by remember { derivedStateOf { listState.firstVisibleItemIndex + 1 } }

    Box(Modifier.fillMaxSize()) {
        Zoomable {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val widthPx = with(LocalDensity.current) { maxWidth.toPx() }.toInt()
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(aspects.size) { i -> PdfPage(d, i, aspects[i], widthPx) }
                }
            }
        }
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.inverseSurface,
            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
        ) {
            Text("$page / ${aspects.size}", color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
        }
    }
}

@Composable
private fun PdfPage(doc: PdfDoc, index: Int, aspect: Float, widthPx: Int) {
    var bmp by remember(doc, index, widthPx) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(doc, index, widthPx) {
        bmp = withContext(Dispatchers.IO) {
            doc.lock.withLock {
                // Render at 1.5x the screen width: crisp when zoomed a bit, without huge bitmaps.
                val w = (widthPx * 3 / 2).coerceAtMost(1800)
                val h = (w / aspect).toInt()
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                b.eraseColor(AColor.WHITE)
                doc.renderer.openPage(index).use { it.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
                b
            }
        }
    }
    Surface(shadowElevation = 2.dp, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().aspectRatio(aspect)) {
        val b = bmp
        if (b == null) Box(Modifier.fillMaxSize()) { CircularProgressIndicator(Modifier.align(Alignment.Center)) }
        else Image(b.asImageBitmap(), contentDescription = "Page ${index + 1}", modifier = Modifier.fillMaxSize())
    }
}
