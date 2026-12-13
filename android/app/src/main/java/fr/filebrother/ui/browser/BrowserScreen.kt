package fr.filebrother.ui.browser

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import fr.filebrother.FileBrotherApp
import fr.filebrother.data.AppState
import fr.filebrother.data.SortMode
import fr.filebrother.data.UiPrefs
import fr.filebrother.data.net.Entry
import fr.filebrother.data.net.SearchHit
import fr.filebrother.data.net.baseName
import fr.filebrother.data.net.childPath
import fr.filebrother.data.net.parentPath
import fr.filebrother.ui.common.EmptyState
import fr.filebrother.ui.common.formatDate
import fr.filebrother.ui.common.formatSize
import fr.filebrother.ui.theme.FileKind
import fr.filebrother.ui.theme.KindTile
import fr.filebrother.ui.theme.hasThumb
import fr.filebrother.ui.theme.isTextPreviewable
import fr.filebrother.ui.theme.kind

private sealed interface Dialog {
    data object NewFolder : Dialog
    data class Rename(val path: String, val name: String) : Dialog
    data class Delete(val paths: List<String>) : Dialog
    data class Details(val path: String, val entry: Entry) : Dialog
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    app: FileBrotherApp,
    ui: UiPrefs,
    openImage: (dir: String, name: String) -> Unit,
    openText: (path: String, entry: Entry) -> Unit,
    openPdf: (path: String, entry: Entry) -> Unit,
    openSettings: () -> Unit,
    vm: BrowserViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val entries by vm.sorted.collectAsStateWithLifecycle()
    val search by vm.search.collectAsStateWithLifecycle()
    val transfers by vm.transfers.collectAsStateWithLifecycle()
    val conflict by vm.conflict.collectAsStateWithLifecycle()
    val preparing by vm.preparing.collectAsStateWithLifecycle()
    val pendingShare by vm.pendingShare.collectAsStateWithLifecycle()
    val pendingMove by vm.pendingMove.collectAsStateWithLifecycle()
    val api = (app.session.state.collectAsStateWithLifecycle().value as? AppState.Ready)?.api
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var dialog by remember { mutableStateOf<Dialog?>(null) }
    var showAddSheet by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.upload(uris)
    }

    LaunchedEffect(Unit) {
        vm.uiEvents.collect { ev ->
            when (ev) {
                is UiEvent.Message -> snackbar.showSnackbar(ev.text)
                is UiEvent.Launch -> runCatching { context.startActivity(ev.intent) }
            }
        }
    }

    val selecting = state.selection.isNotEmpty()
    BackHandler(enabled = selecting || search.active || state.path != "/") {
        when {
            selecting -> vm.clearSelection()
            search.active -> vm.setSearchActive(false)
            else -> vm.up()
        }
    }

    fun openEntry(path: String, e: Entry) {
        when {
            e.isDir -> { vm.setSearchActive(false); vm.open(path) }
            e.hasThumb() -> openImage(parentPath(path), e.name)
            e.kind() == FileKind.Pdf -> openPdf(path, e)
            e.isTextPreviewable() && e.size < 50L * 1024 * 1024 -> openText(path, e)
            else -> dialog = Dialog.Details(path, e)
        }
    }

    val menuActions = EntryActions(
        onRename = { p, e -> dialog = Dialog.Rename(p, e.name) },
        onMove = { p, _ -> vm.startMove(listOf(p)) },
        onDownload = { p, e -> vm.download(listOf(p to e)) },
        onShare = { p, e -> vm.share(listOf(p to e)) },
        onDelete = { p, _ -> dialog = Dialog.Delete(listOf(p)) },
        onDetails = { p, e -> dialog = Dialog.Details(p, e) },
    )

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            when {
                selecting -> SelectionBar(
                    count = state.selection.size,
                    onClose = vm::clearSelection,
                    onSelectAll = vm::selectAll,
                    onDownload = { vm.download(vm.selectedEntries().map { childPath(state.path, it.name) to it }) },
                    onShare = { vm.share(vm.selectedEntries().map { childPath(state.path, it.name) to it }) },
                    onMove = { vm.startMove(vm.selectedEntries().map { childPath(state.path, it.name) }) },
                    onDelete = { dialog = Dialog.Delete(vm.selectedEntries().map { childPath(state.path, it.name) }) },
                    onRename = vm.selectedEntries().singleOrNull()?.let { e -> { dialog = Dialog.Rename(childPath(state.path, e.name), e.name) } },
                )
                search.active -> SearchBar(
                    query = search.query,
                    scope = if (state.path == "/") "everywhere" else baseName(state.path),
                    onQuery = vm::setQuery,
                    onClose = { vm.setSearchActive(false) },
                )
                else -> LargeTopAppBar(
                    title = {
                        Text(
                            if (state.path == "/") "My files" else baseName(state.path),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        if (state.path != "/") {
                            IconButton(onClick = { vm.up() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Up") }
                        }
                    },
                    actions = {
                        IconButton(onClick = { vm.setSearchActive(true) }) { Icon(Icons.Rounded.Search, "Search") }
                        IconButton(onClick = { vm.setGrid(!ui.grid) }) {
                            Icon(if (ui.grid) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView, "Toggle layout")
                        }
                        SortMenu(ui.sort, vm::setSort)
                        IconButton(onClick = openSettings) { Icon(Icons.Rounded.Settings, "Settings") }
                    },
                    scrollBehavior = scrollBehavior,
                    colors = TopAppBarDefaults.largeTopAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                )
            }
        },
        floatingActionButton = {
            AnimatedVisibility(
                visible = !selecting && !search.active && pendingShare.isEmpty() && pendingMove == null,
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
            ) {
                ExtendedFloatingActionButton(
                    onClick = { showAddSheet = true },
                    icon = { Icon(Icons.Rounded.Add, null) },
                    text = { Text("Add") },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                )
            }
        },
        bottomBar = {
            when {
                pendingShare.isNotEmpty() -> ActionBanner(
                    text = if (pendingShare.size == 1) "Choose a folder for 1 shared file" else "Choose a folder for ${pendingShare.size} shared files",
                    confirm = "Upload here",
                    icon = Icons.Rounded.CloudUpload,
                    onConfirm = vm::uploadSharedHere,
                    onCancel = vm::cancelShared,
                )
                pendingMove != null -> {
                    val m = pendingMove!!
                    val invalid = m.paths.any { p -> state.path == p || state.path.startsWith("$p/") }
                    ActionBanner(
                        text = if (m.paths.size == 1) "Move “${baseName(m.paths[0])}” to this folder?" else "Move ${m.paths.size} items to this folder?",
                        confirm = "Move here",
                        icon = Icons.AutoMirrored.Rounded.DriveFileMove,
                        enabled = !invalid,
                        onConfirm = vm::moveHere,
                        onCancel = vm::cancelMove,
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (!search.active) Breadcrumbs(state.path, onNavigate = vm::open)
            AnimatedVisibility(transfers != null) {
                transfers?.let { TransferStrip(it) }
            }
            if (search.active) {
                SearchResults(search, api, onOpen = { hit -> openEntry(hit.path, hit.toEntry()) })
            } else {
                PullToRefreshBox(
                    isRefreshing = state.loading && state.entries.isNotEmpty(),
                    onRefresh = { vm.refresh() },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    AnimatedContent(
                        targetState = state.path,
                        transitionSpec = {
                            val deeper = targetState.length > initialState.length
                            (slideInHorizontally { if (deeper) it / 5 else -it / 5 } + fadeIn()) togetherWith fadeOut()
                        },
                        label = "folder",
                    ) { path ->
                        // Only render content for the folder the state actually belongs to.
                        val list = if (path == state.path) entries else emptyList()
                        when {
                            path != state.path || (state.loading && list.isEmpty()) ->
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                            state.error != null && list.isEmpty() ->
                                ErrorState(state.error!!, onRetry = { vm.refresh() })
                            list.isEmpty() ->
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    EmptyState("Nothing here yet", "Tap Add to upload files or create a folder.")
                                }
                            ui.grid -> EntryGrid(list, path, state.selection, api, selecting,
                                onClick = { e -> if (selecting) vm.toggle(e.name) else openEntry(childPath(path, e.name), e) },
                                onLongClick = { e -> vm.toggle(e.name) },
                                actions = menuActions,
                            )
                            else -> EntryList(list, path, state.selection, api, selecting,
                                onClick = { e -> if (selecting) vm.toggle(e.name) else openEntry(childPath(path, e.name), e) },
                                onLongClick = { e -> vm.toggle(e.name) },
                                actions = menuActions,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddSheet) {
        AddSheet(
            onDismiss = { showAddSheet = false },
            onUpload = { showAddSheet = false; picker.launch(arrayOf("*/*")) },
            onNewFolder = { showAddSheet = false; dialog = Dialog.NewFolder },
        )
    }

    when (val d = dialog) {
        Dialog.NewFolder -> NameDialog(
            title = "New folder",
            initial = "",
            confirm = "Create",
            existing = entries.map { it.name }.toSet(),
            onDismiss = { dialog = null },
            onConfirm = { vm.mkdir(it); dialog = null },
        )
        is Dialog.Rename -> NameDialog(
            title = "Rename",
            initial = d.name,
            confirm = "Rename",
            existing = entries.map { it.name }.toSet() - d.name,
            onDismiss = { dialog = null },
            onConfirm = { vm.rename(d.path, it); dialog = null },
        )
        is Dialog.Delete -> DeleteDialog(
            count = d.paths.size,
            name = baseName(d.paths.first()),
            onDismiss = { dialog = null },
            onConfirm = { vm.delete(d.paths); dialog = null },
        )
        is Dialog.Details -> DetailsSheet(
            path = d.path,
            entry = d.entry,
            onDismiss = { dialog = null },
            onOpenWith = { vm.openWith(d.path, d.entry); dialog = null },
            onDownload = { vm.download(listOf(d.path to d.entry)); dialog = null },
            onShare = { vm.share(listOf(d.path to d.entry)); dialog = null },
        )
        null -> {}
    }

    conflict?.let { c -> ConflictDialog(c, onResolve = vm::resolveConflict) }
    preparing?.let { p -> PreparingDialog(p, onCancel = vm::cancelPreparing) }
}

// ---------------------------------------------------------------------------

data class EntryActions(
    val onRename: (String, Entry) -> Unit,
    val onMove: (String, Entry) -> Unit,
    val onDownload: (String, Entry) -> Unit,
    val onShare: (String, Entry) -> Unit,
    val onDelete: (String, Entry) -> Unit,
    val onDetails: (String, Entry) -> Unit,
)

@Composable
private fun SortMenu(current: SortMode, onSort: (SortMode) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, "Sort") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(SortMode.Name to "Name", SortMode.Date to "Newest first", SortMode.Size to "Largest first").forEach { (m, label) ->
                DropdownMenuItem(
                    text = { Text(label, fontWeight = if (m == current) FontWeight.ExtraBold else null) },
                    leadingIcon = { if (m == current) Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary) else Icon(Icons.Rounded.SwapVert, null) },
                    onClick = { onSort(m); open = false },
                )
            }
        }
    }
}

@Composable
private fun Breadcrumbs(path: String, onNavigate: (String) -> Unit) {
    val parts = if (path == "/") emptyList() else path.trim('/').split('/')
    val state = rememberLazyListState()
    LaunchedEffect(path) { state.animateScrollToItem(parts.size.coerceAtLeast(0)) }
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item {
            Crumb(label = "Home", icon = true, current = parts.isEmpty()) { onNavigate("/") }
        }
        itemsIndexed(parts) { i, part ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp))
                Crumb(label = part, icon = false, current = i == parts.lastIndex) {
                    onNavigate("/" + parts.take(i + 1).joinToString("/"))
                }
            }
        }
    }
}

@Composable
private fun Crumb(label: String, icon: Boolean, current: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (current) cs.secondaryContainer else Color.Transparent,
        contentColor = if (current) cs.onSecondaryContainer else cs.onSurfaceVariant,
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon) Icon(Icons.Rounded.Home, null, modifier = Modifier.size(18.dp).padding(end = 4.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
private fun TransferStrip(t: TransferSummary) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            val parts = buildList {
                if (t.uploads > 0) add(if (t.uploads == 1) "Uploading 1 file" else "Uploading ${t.uploads} files")
                if (t.downloads > 0) add(if (t.downloads == 1) "Downloading 1 file" else "Downloading ${t.downloads} files")
            }
            Text(parts.joinToString(" · "), style = MaterialTheme.typography.titleSmall)
            Text(t.label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(8.dp))
            val p = t.progress
            if (p == null) LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape))
            else LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().clip(CircleShape))
        }
    }
}

@Composable
private fun ErrorState(msg: String, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Oops", style = MaterialTheme.typography.headlineMedium)
        Text(msg, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
        Button(onClick = onRetry) { Text("Try again") }
    }
}

@Composable
private fun Thumb(entry: Entry, path: String, api: fr.filebrother.data.net.Api?, size: androidx.compose.ui.unit.Dp) {
    if (entry.hasThumb() && api != null) {
        Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.28f)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
            AsyncImage(
                model = api.thumbUrl(path, 192, entry.mtime).toString(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    } else {
        KindTile(entry.kind(), size)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryList(
    entries: List<Entry>,
    dir: String,
    selection: Set<String>,
    api: fr.filebrother.data.net.Api?,
    selecting: Boolean,
    onClick: (Entry) -> Unit,
    onLongClick: (Entry) -> Unit,
    actions: EntryActions,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 96.dp)) {
        items(entries, key = { it.name }) { e ->
            val selected = e.name in selection
            val path = childPath(dir, e.name)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                    .combinedClickable(onClick = { onClick(e) }, onLongClick = { onLongClick(e) })
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .animateItem(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    Thumb(e, path, api, 48.dp)
                    if (selected) SelectedBadge(Modifier.align(Alignment.BottomEnd))
                }
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    Text(e.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        (if (e.isDir) "Folder" else formatSize(e.size)) + " · " + formatDate(e.mtime),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                if (!selecting) EntryMenu(path, e, actions)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryGrid(
    entries: List<Entry>,
    dir: String,
    selection: Set<String>,
    api: fr.filebrother.data.net.Api?,
    selecting: Boolean,
    onClick: (Entry) -> Unit,
    onLongClick: (Entry) -> Unit,
    actions: EntryActions,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(112.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 96.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(entries, key = { it.name }) { e ->
            val selected = e.name in selection
            val path = childPath(dir, e.name)
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                ),
                modifier = Modifier
                    .animateItem()
                    .clip(MaterialTheme.shapes.medium)
                    .combinedClickable(onClick = { onClick(e) }, onLongClick = { onLongClick(e) })
                    .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium) else Modifier),
            ) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f).padding(6.dp)) {
                    if (e.hasThumb() && api != null) {
                        AsyncImage(
                            model = api.thumbUrl(path, 384, e.mtime).toString(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        )
                    } else {
                        KindTile(e.kind(), 64.dp, Modifier.align(Alignment.Center))
                    }
                    if (selected) SelectedBadge(Modifier.align(Alignment.TopEnd).padding(4.dp))
                    else if (!selecting) Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(36.dp),
                    ) { EntryMenu(path, e, actions, compact = true) }
                }
                Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
                    Text(
                        e.name,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (e.isDir) "Folder" else formatSize(e.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun SelectedBadge(modifier: Modifier = Modifier) {
    Icon(
        Icons.Rounded.CheckCircle,
        "Selected",
        tint = MaterialTheme.colorScheme.primary,
        modifier = modifier.size(22.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface),
    )
}

@Composable
private fun EntryMenu(path: String, e: Entry, a: EntryActions, compact: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = if (compact) Modifier.size(36.dp) else Modifier) {
            Icon(Icons.Rounded.MoreVert, "More", modifier = if (compact) Modifier.size(20.dp) else Modifier)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            fun item(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, action: (String, Entry) -> Unit) =
                @Composable { DropdownMenuItem(text = { Text(label) }, leadingIcon = { Icon(icon, null) }, onClick = { open = false; action(path, e) }) }
            if (!e.isDir) {
                item("Download", Icons.Rounded.Download, a.onDownload)()
                item("Share", Icons.Rounded.Share, a.onShare)()
            }
            item("Rename", Icons.Rounded.DriveFileRenameOutline, a.onRename)()
            item("Move", Icons.AutoMirrored.Rounded.DriveFileMove, a.onMove)()
            item("Details", Icons.Rounded.Info, a.onDetails)()
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = MaterialTheme.colorScheme.error) },
                onClick = { open = false; a.onDelete(path, e) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionBar(
    count: Int,
    onClose: () -> Unit,
    onSelectAll: () -> Unit,
    onDownload: () -> Unit,
    onShare: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
    onRename: (() -> Unit)?,
) {
    TopAppBar(
        title = { Text("$count selected") },
        navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Clear selection") } },
        actions = {
            IconButton(onClick = onSelectAll) { Icon(Icons.Rounded.SelectAll, "Select all") }
            IconButton(onClick = onDownload) { Icon(Icons.Rounded.Download, "Download") }
            IconButton(onClick = onShare) { Icon(Icons.Rounded.Share, "Share") }
            var more by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { more = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                    if (onRename != null) DropdownMenuItem(
                        text = { Text("Rename") },
                        leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, null) },
                        onClick = { more = false; onRename() },
                    )
                    DropdownMenuItem(
                        text = { Text("Move") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.DriveFileMove, null) },
                        onClick = { more = false; onMove() },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { more = false; onDelete() },
                    )
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            navigationIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            actionIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBar(query: String, scope: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TopAppBar(
        title = {
            TextField(
                value = query,
                onValueChange = onQuery,
                placeholder = { Text("Search $scope") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Rounded.Close, "Clear") }
                },
                modifier = Modifier.fillMaxWidth().padding(end = 12.dp).focusRequester(focus),
            )
        },
        navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Close search") } },
    )
}

@Composable
private fun SearchResults(search: SearchState, api: fr.filebrother.data.net.Api?, onOpen: (SearchHit) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        if (search.searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        when {
            search.query.isBlank() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState("Fuzzy search", "Type a few letters in order, like “hol24” for holidays-2024.")
            }
            search.results.isEmpty() && !search.searching -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState("No matches", "Try fewer letters, or search from a higher folder.")
            }
            else -> LazyColumn(contentPadding = PaddingValues(8.dp, 4.dp, 8.dp, 32.dp)) {
                items(search.results, key = { it.path }) { hit ->
                    val e = hit.toEntry()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .clickable { onOpen(hit) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Thumb(e, hit.path, api, 44.dp)
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                            Text(highlight(hit.name, hit.positions), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                parentPath(hit.path),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (search.truncated) item {
                    Text(
                        "Search stopped early: the folder is very large. Search from a subfolder for complete results.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }
}

/** Highlights matched characters. Positions are code-point indices from the server. */
@Composable
private fun highlight(name: String, positions: List<Int>) = buildAnnotatedString {
    val set = positions.toSet()
    val color = MaterialTheme.colorScheme.primary
    var cp = 0
    var i = 0
    while (i < name.length) {
        val c = name.codePointAt(i)
        val len = Character.charCount(c)
        val s = name.substring(i, i + len)
        if (cp in set) withStyle(SpanStyle(color = color, fontWeight = FontWeight.Black)) { append(s) } else append(s)
        i += len
        cp++
    }
}

@Composable
private fun ActionBanner(
    text: String,
    confirm: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean = true,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null)
            Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
            TextButton(onClick = onCancel) { Text("Cancel") }
            Spacer(Modifier.width(4.dp))
            Button(onClick = onConfirm, enabled = enabled) { Text(confirm) }
        }
    }
}
