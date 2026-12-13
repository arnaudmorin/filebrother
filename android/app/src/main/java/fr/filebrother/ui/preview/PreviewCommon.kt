package fr.filebrother.ui.preview

import android.content.Context
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import android.widget.Toast
import fr.filebrother.data.net.Api
import fr.filebrother.data.net.Entry
import fr.filebrother.transfer.CacheFiles
import fr.filebrother.transfer.Transfers
import fr.filebrother.ui.setup.friendly

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreviewTopBar(
    title: String,
    subtitle: String?,
    onBack: () -> Unit,
    onDownload: () -> Unit,
    onShare: () -> Unit,
    onOpenWith: () -> Unit,
    colors: TopAppBarColors = TopAppBarDefaults.topAppBarColors(),
) {
    TopAppBar(
        title = {
            androidx.compose.foundation.layout.Column {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1) }
            }
        },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
        actions = {
            IconButton(onClick = onDownload) { Icon(Icons.Rounded.Download, "Download") }
            IconButton(onClick = onShare) { Icon(Icons.Rounded.Share, "Share") }
            IconButton(onClick = onOpenWith) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Open with") }
        },
        colors = colors,
    )
}

/** Download / share / open-with shared by every preview screen. */
class PreviewActions(private val context: Context, private val api: Api?) {
    fun download(path: String, e: Entry) {
        Transfers.download(context, path, e.size)
        Toast.makeText(context, "Downloading to Downloads/FileBrother", Toast.LENGTH_SHORT).show()
    }

    suspend fun share(path: String, e: Entry) = launchCached(path, e) { f ->
        CacheFiles.shareIntent(context, listOf(f to e.mime))
    }

    suspend fun openWith(path: String, e: Entry) = launchCached(path, e) { f ->
        CacheFiles.openWithIntent(context, f, e.mime)
    }

    private suspend fun launchCached(path: String, e: Entry, build: (java.io.File) -> android.content.Intent) {
        val api = api ?: return
        try {
            val f = CacheFiles.fetch(context, api, path, e)
            context.startActivity(build(f).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (ex: kotlinx.coroutines.CancellationException) {
            throw ex
        } catch (ex: Exception) {
            Toast.makeText(context, ex.friendly(), Toast.LENGTH_LONG).show()
        }
    }
}

/** Pinch to zoom, pan when zoomed, double-tap to toggle 2.5x. Doesn't steal swipes when not zoomed. */
@Composable
fun Zoomable(modifier: Modifier = Modifier, onTap: (() -> Unit)? = null, content: @Composable () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    fun clamp(o: Offset, s: Float): Offset {
        val maxX = (size.width * (s - 1f)) / 2f
        val maxY = (size.height * (s - 1f)) / 2f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    val state = rememberTransformableState { zoom, pan, _ ->
        val s = (scale * zoom).coerceIn(1f, 6f)
        scale = s
        offset = clamp(offset + pan * s, s)
    }
    Box(
        modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTap?.invoke() },
                    onDoubleTap = { tap ->
                        if (scale > 1f) {
                            scale = 1f; offset = Offset.Zero
                        } else {
                            val s = 2.5f
                            val center = Offset(size.width / 2f, size.height / 2f)
                            scale = s
                            offset = clamp((center - tap) * (s - 1f), s)
                        }
                    },
                )
            }
            .transformable(state, canPan = { scale > 1f })
            .graphicsLayer {
                scaleX = scale; scaleY = scale
                translationX = offset.x; translationY = offset.y
            },
    ) { content() }
}
