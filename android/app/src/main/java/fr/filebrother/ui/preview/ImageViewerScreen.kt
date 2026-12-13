package fr.filebrother.ui.preview

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.SubcomposeAsyncImage
import fr.filebrother.FileBrotherApp
import fr.filebrother.data.AppState
import fr.filebrother.data.net.Entry
import fr.filebrother.data.net.childPath
import fr.filebrother.ui.common.formatSize
import fr.filebrother.ui.setup.friendly
import fr.filebrother.ui.theme.hasThumb
import kotlinx.coroutines.launch

/** Full-screen image viewer that swipes through every image of the folder. */
@Composable
fun ImageViewerScreen(app: FileBrotherApp, dir: String, name: String, onBack: () -> Unit) {
    val api = (app.session.state.collectAsStateWithLifecycle().value as? AppState.Ready)?.api
    var images by remember { mutableStateOf<List<Entry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var chrome by remember { mutableStateOf(true) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val actions = remember(api) { PreviewActions(context, api) }

    LaunchedEffect(dir) {
        try {
            images = api?.list(dir)?.entries?.filter { it.hasThumb() }?.sortedBy { it.name.lowercase() }
        } catch (e: Exception) {
            error = e.friendly()
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val list = images
        when {
            error != null -> Text(error!!, color = Color.White, modifier = Modifier.align(Alignment.Center))
            list == null || api == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            list.isEmpty() -> Text("Image not found", color = Color.White, modifier = Modifier.align(Alignment.Center))
            else -> {
                val start = list.indexOfFirst { it.name == name }.coerceAtLeast(0)
                val pager = rememberPagerState(initialPage = start) { list.size }
                HorizontalPager(pager, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 1) { page ->
                    val e = list[page]
                    Zoomable(onTap = { chrome = !chrome }) {
                        SubcomposeAsyncImage(
                            // A 2048px rendition keeps previews fast; "Open with" gives the original.
                            model = api.thumbUrl(childPath(dir, e.name), 2048, e.mtime).toString(),
                            contentDescription = e.name,
                            contentScale = ContentScale.Fit,
                            loading = { Box(Modifier.fillMaxSize()) { CircularProgressIndicator(Modifier.align(Alignment.Center)) } },
                            error = { Box(Modifier.fillMaxSize()) { Text("Can't show this image", color = Color.White, modifier = Modifier.align(Alignment.Center)) } },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                val cur = list[pager.currentPage]
                val curPath = childPath(dir, cur.name)
                AnimatedVisibility(chrome, enter = fadeIn(), exit = fadeOut()) {
                    PreviewTopBar(
                        title = cur.name,
                        subtitle = "${pager.currentPage + 1} of ${list.size} · ${formatSize(cur.size)}",
                        onBack = onBack,
                        onDownload = { actions.download(curPath, cur) },
                        onShare = { scope.launch { actions.share(curPath, cur) } },
                        onOpenWith = { scope.launch { actions.openWith(curPath, cur) } },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Black.copy(alpha = 0.55f),
                            titleContentColor = Color.White,
                            navigationIconContentColor = Color.White,
                            actionIconContentColor = Color.White,
                        ),
                    )
                }
            }
        }
    }
}
