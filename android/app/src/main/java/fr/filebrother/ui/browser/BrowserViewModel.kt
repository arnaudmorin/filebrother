package fr.filebrother.ui.browser

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import fr.filebrother.FileBrotherApp
import fr.filebrother.data.AppState
import fr.filebrother.data.PendingMove
import fr.filebrother.data.SortMode
import fr.filebrother.data.net.Api
import fr.filebrother.data.net.Entry
import fr.filebrother.data.net.SearchHit
import fr.filebrother.data.net.baseName
import fr.filebrother.data.net.childPath
import fr.filebrother.data.net.parentPath
import fr.filebrother.transfer.CacheFiles
import fr.filebrother.transfer.ConflictPolicy
import fr.filebrother.transfer.Transfers
import fr.filebrother.ui.setup.friendly
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BrowserState(
    val path: String = "/",
    val entries: List<Entry> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val selection: Set<String> = emptySet(), // names in current folder
)

data class SearchState(
    val active: Boolean = false,
    val query: String = "",
    val results: List<SearchHit> = emptyList(),
    val searching: Boolean = false,
    val truncated: Boolean = false,
)

/** Upload waiting for the user to decide what to do about existing names. */
data class UploadConflict(val sources: List<BrowserViewModel.Source>, val dir: String, val existing: List<String>)

data class Preparing(val label: String, val progress: Float)

data class TransferSummary(val uploads: Int, val downloads: Int, val progress: Float?, val label: String)

sealed interface UiEvent {
    data class Message(val text: String) : UiEvent
    data class Launch(val intent: Intent) : UiEvent
}

class BrowserViewModel(app: Application) : AndroidViewModel(app) {
    private val fb = app as FileBrotherApp
    private val session = fb.session
    private val api: Api? get() = (session.state.value as? AppState.Ready)?.api

    private val _state = MutableStateFlow(BrowserState())
    val state: StateFlow<BrowserState> = _state

    private val _search = MutableStateFlow(SearchState())
    val search: StateFlow<SearchState> = _search

    val conflict = MutableStateFlow<UploadConflict?>(null)
    val preparing = MutableStateFlow<Preparing?>(null)
    val pendingShare = session.pendingShare
    val pendingMove = session.pendingMove

    private val events = Channel<UiEvent>(Channel.BUFFERED)
    val uiEvents = events.receiveAsFlow()

    private var loadJob: Job? = null
    private var searchJob: Job? = null
    private var prepJob: Job? = null
    private val seenFinished = mutableSetOf<java.util.UUID>()

    val sorted: StateFlow<List<Entry>> = combine(_state.map { it.entries }, fb.prefs.ui.map { it.sort }) { list, sort ->
        val cmp = when (sort) {
            SortMode.Name -> compareBy<Entry, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
            SortMode.Date -> compareByDescending { it.mtime }
            SortMode.Size -> compareByDescending<Entry> { it.size }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        }
        list.sortedWith(compareByDescending<Entry> { it.isDir }.then(cmp))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val transfers: StateFlow<TransferSummary?> =
        WorkManager.getInstance(app).getWorkInfosByTagFlow(Transfers.TAG).map { infos ->
            handleFinished(infos)
            val running = infos.filter { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
            if (running.isEmpty()) return@map null
            val ups = running.count { Transfers.TAG_UPLOAD in it.tags }
            val progresses = running.mapNotNull { info ->
                info.progress.getInt(Transfers.KEY_PROGRESS, -1).takeIf { it >= 0 }
            }
            val active = running.firstOrNull { it.state == WorkInfo.State.RUNNING }
            TransferSummary(
                uploads = ups,
                downloads = running.size - ups,
                progress = if (progresses.isEmpty()) null else progresses.average().toFloat() / 100f,
                label = active?.progress?.getString(Transfers.KEY_NAME) ?: "Waiting…",
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    init {
        load("/")
        @OptIn(FlowPreview::class)
        viewModelScope.launch {
            _search.map { it.query.trim() to it.active }
                .distinctUntilChanged()
                .debounce(250)
                .collect { (q, active) -> if (active) runSearch(q) }
        }
    }

    private var primed = false

    private fun handleFinished(infos: List<WorkInfo>) {
        if (!primed) {
            // Transfers that finished before this screen opened were already notified.
            primed = true
            infos.filter { it.state.isFinished }.forEach { seenFinished.add(it.id) }
            return
        }
        var refresh = false
        for (info in infos) {
            if (!info.state.isFinished || !seenFinished.add(info.id)) continue
            val out = info.outputData
            if (info.state == WorkInfo.State.SUCCEEDED && out.getString(Transfers.KEY_KIND) == "upload" &&
                out.getString(Transfers.KEY_DIR) == _state.value.path
            ) refresh = true
            if (info.state == WorkInfo.State.FAILED) {
                out.getString(Transfers.KEY_ERROR)?.let { err ->
                    val name = out.getString(Transfers.KEY_NAME) ?: "Transfer"
                    events.trySend(UiEvent.Message("$name: $err"))
                }
            }
        }
        if (refresh) refresh(quiet = true)
    }

    // ---- navigation ----

    fun load(path: String, quiet: Boolean = false) {
        val api = api ?: return
        loadJob?.cancel()
        _state.update {
            if (it.path == path) it.copy(loading = !quiet, error = null)
            else BrowserState(path = path, loading = true)
        }
        loadJob = viewModelScope.launch {
            try {
                val l = api.list(path)
                _state.update { if (it.path == path) it.copy(entries = l.entries, loading = false, error = null, selection = it.selection.filter { n -> l.entries.any { e -> e.name == n } }.toSet()) else it }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { if (it.path == path) it.copy(loading = false, error = e.friendly()) else it }
            }
        }
    }

    fun refresh(quiet: Boolean = false) = load(_state.value.path, quiet)
    fun open(dir: String) = load(dir)
    fun up(): Boolean {
        val p = _state.value.path
        if (p == "/") return false
        load(parentPath(p))
        return true
    }

    // ---- selection ----

    fun toggle(name: String) = _state.update {
        it.copy(selection = if (name in it.selection) it.selection - name else it.selection + name)
    }

    fun selectAll() = _state.update { it.copy(selection = it.entries.map { e -> e.name }.toSet()) }
    fun clearSelection() = _state.update { it.copy(selection = emptySet()) }
    fun selectedEntries(): List<Entry> = _state.value.let { s -> s.entries.filter { it.name in s.selection } }

    // ---- search ----

    fun setSearchActive(active: Boolean) = _search.update {
        if (active) it.copy(active = true) else SearchState()
    }

    fun setQuery(q: String) = _search.update { it.copy(query = q) }

    private fun runSearch(q: String) {
        searchJob?.cancel()
        if (q.isEmpty()) {
            _search.update { it.copy(results = emptyList(), searching = false, truncated = false) }
            return
        }
        val api = api ?: return
        val base = _state.value.path
        searchJob = viewModelScope.launch {
            _search.update { it.copy(searching = true) }
            try {
                val r = api.search(base, q)
                _search.update { if (it.query.trim() == q) it.copy(results = r.results, truncated = r.truncated, searching = false) else it }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _search.update { it.copy(searching = false) }
                events.trySend(UiEvent.Message(e.friendly()))
            }
        }
    }

    // ---- file operations ----

    private fun op(success: String?, block: suspend (Api) -> Unit) {
        val api = api ?: return
        viewModelScope.launch {
            try {
                block(api)
                success?.let { events.send(UiEvent.Message(it)) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                events.send(UiEvent.Message(e.friendly()))
            }
            refresh(quiet = true)
        }
    }

    fun mkdir(name: String) {
        val dir = _state.value.path
        op(null) { it.mkdir(childPath(dir, name.trim())) }
    }

    fun rename(path: String, newName: String) {
        op(null) { it.move(path, childPath(parentPath(path), newName.trim())) }
    }

    fun delete(paths: List<String>) {
        clearSelection()
        op(if (paths.size == 1) "Moved to the server trash" else "${paths.size} items moved to the server trash") { api ->
            paths.forEach { api.delete(it) }
        }
    }

    fun startMove(paths: List<String>) {
        clearSelection()
        pendingMove.value = PendingMove(paths)
    }

    fun cancelMove() { pendingMove.value = null }

    fun moveHere() {
        val move = pendingMove.value ?: return
        val dir = _state.value.path
        pendingMove.value = null
        op(if (move.paths.size == 1) "Moved" else "${move.paths.size} items moved") { api ->
            move.paths.forEach { p ->
                val target = childPath(dir, baseName(p))
                if (target != p) api.move(p, target)
            }
        }
    }

    // ---- transfers ----

    fun download(items: List<Pair<String, Entry>>) {
        clearSelection()
        val files = items.filter { !it.second.isDir }
        if (files.size < items.size) events.trySend(UiEvent.Message("Folders can't be downloaded, only files"))
        files.forEach { (p, e) -> Transfers.download(getApplication(), p, e.size) }
        if (files.isNotEmpty()) {
            events.trySend(UiEvent.Message(if (files.size == 1) "Downloading to Downloads/FileBrother" else "Downloading ${files.size} files to Downloads/FileBrother"))
        }
    }

    /** A file to upload: a picked document, or a cached copy of a shared one. */
    sealed interface Source {
        data class Document(val uri: Uri) : Source
        data class Staged(val file: java.io.File) : Source
    }

    fun upload(uris: List<Uri>) = uploadSources(uris.map { Source.Document(it) }, _state.value.path)

    private fun uploadSources(sources: List<Source>, dir: String) {
        val api = api ?: return
        if (sources.isEmpty()) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val names = sources.map {
                when (it) {
                    is Source.Document -> Transfers.displayName(ctx, it.uri)
                    is Source.Staged -> it.file.name
                }
            }
            val existing = try {
                val listing = if (dir == _state.value.path) _state.value.entries else api.list(dir).entries
                listing.map { it.name }.toSet()
            } catch (e: Exception) {
                emptySet()
            }
            val clash = names.filter { it in existing }
            if (clash.isEmpty()) startUpload(sources, dir, ConflictPolicy.KeepBoth)
            else conflict.value = UploadConflict(sources, dir, clash)
        }
    }

    fun resolveConflict(policy: ConflictPolicy?) {
        val c = conflict.value ?: return
        conflict.value = null
        if (policy != null) startUpload(c.sources, c.dir, policy)
        else c.sources.filterIsInstance<Source.Staged>().forEach { it.file.parentFile?.deleteRecursively() }
    }

    private fun startUpload(sources: List<Source>, dir: String, policy: ConflictPolicy) {
        val ctx = getApplication<Application>()
        sources.forEach {
            when (it) {
                is Source.Document -> Transfers.upload(ctx, it.uri, dir, policy)
                is Source.Staged -> Transfers.upload(ctx, it.file, dir, policy)
            }
        }
        events.trySend(UiEvent.Message(if (sources.size == 1) "Uploading 1 file" else "Uploading ${sources.size} files"))
    }

    /** Files shared from another app: copy them now, while we're still allowed to read them. */
    fun uploadSharedHere() {
        val uris = pendingShare.value
        pendingShare.value = emptyList()
        val dir = _state.value.path
        val ctx = getApplication<Application>()
        prepJob?.cancel()
        prepJob = viewModelScope.launch {
            val staged = mutableListOf<java.io.File>()
            try {
                uris.forEachIndexed { i, uri ->
                    preparing.value = Preparing(if (uris.size == 1) "1 shared file" else "${uris.size} shared files", i.toFloat() / uris.size)
                    staged += kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Transfers.stage(ctx, uri) }
                }
                preparing.value = null
                uploadSources(staged.map { Source.Staged(it) }, dir)
            } catch (e: Exception) {
                preparing.value = null
                staged.forEach { it.parentFile?.deleteRecursively() }
                if (e is kotlinx.coroutines.CancellationException) throw e
                events.send(UiEvent.Message("Couldn't read the shared files: ${e.friendly()}"))
            }
        }
    }

    fun cancelShared() { pendingShare.value = emptyList() }

    /** Downloads files to the cache, then hands them to the system share sheet. */
    fun share(items: List<Pair<String, Entry>>) {
        clearSelection()
        val files = items.filter { !it.second.isDir }
        if (files.isEmpty()) {
            events.trySend(UiEvent.Message("Folders can't be shared, only files"))
            return
        }
        prepareThen(files) { cached ->
            CacheFiles.shareIntent(getApplication(), cached.zip(files) { f, (_, e) -> f to e.mime })
        }
    }

    fun openWith(path: String, entry: Entry) {
        prepareThen(listOf(path to entry)) { cached ->
            CacheFiles.openWithIntent(getApplication(), cached[0], entry.mime)
        }
    }

    private fun prepareThen(files: List<Pair<String, Entry>>, build: (List<java.io.File>) -> Intent) {
        val api = api ?: return
        prepJob?.cancel()
        prepJob = viewModelScope.launch {
            try {
                val total = files.sumOf { it.second.size }.coerceAtLeast(1)
                var done = 0L
                val cached = files.map { (p, e) ->
                    val label = if (files.size == 1) e.name else "${files.size} files"
                    preparing.value = Preparing(label, done.toFloat() / total)
                    val f = CacheFiles.fetch(getApplication(), api, p, e) { frac ->
                        preparing.value = Preparing(label, (done + e.size * frac) / total)
                    }
                    done += e.size
                    f
                }
                preparing.value = null
                events.send(UiEvent.Launch(build(cached)))
            } catch (e: kotlinx.coroutines.CancellationException) {
                preparing.value = null
                throw e
            } catch (e: Exception) {
                preparing.value = null
                events.send(UiEvent.Message(e.friendly()))
            }
        }
    }

    fun cancelPreparing() {
        prepJob?.cancel()
        preparing.value = null
    }

    fun setSort(s: SortMode) = viewModelScope.launch { fb.prefs.setSort(s) }
    fun setGrid(g: Boolean) = viewModelScope.launch { fb.prefs.setGrid(g) }
}
