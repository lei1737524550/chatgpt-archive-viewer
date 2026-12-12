package dev.cain.archive

import android.app.Application
import android.content.*
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.*
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

data class ImportStatus(val name: String, val index: Int, val total: Int, val step: Step)

data class Session(
    val v: Version,
    val tree: Tree,
    val file: File,
    val tip: String?,
    val anchor: String?,
    val offset: Int,
    val hit: String?,
    val page: Int,
)

class ArchiveModel(private val app: Application) : AndroidViewModel(app) {
    val store = Store(app)
    private val prefs = app.getSharedPreferences("display", Context.MODE_PRIVATE)
    var language by mutableStateOf(prefs.getString("language", "").orEmpty())
        private set

    fun switchLanguage(code: String) {
        language = code
        prefs.edit().putString("language", code).apply()
    }

    private val t
        get() = Words.localized(app, language)

    var threshold by mutableIntStateOf(prefs.getInt("threshold", 2400))
        private set

    val progress = MutableStateFlow<ImportStatus?>(null)
    var errors by mutableStateOf<List<String>>(emptyList())
        private set

    var notice by mutableStateOf<String?>(null)
    var sources by mutableStateOf<List<Source>>(emptyList())
        private set

    var revision by mutableIntStateOf(0)
        private set

    var session by mutableStateOf<Session?>(null)
        private set

    private var worker: Job? = null
    private var opening: Job? = null
    private val ready =
        viewModelScope.async(Dispatchers.IO) {
            store.cleanup()
            store.sources()
        }

    init {
        viewModelScope.launch {
            sources = ready.await()
            val id = prefs.getString("conversation", null)
            if (id != null)
                withContext(Dispatchers.IO) { store.versions(id).firstOrNull() }?.let { open(it) }
        }
    }

    fun setLimit(value: Int) {
        threshold = value.coerceIn(80, 100000)
        prefs.edit().putInt("threshold", threshold).apply()
    }

    fun clearErrors() {
        errors = emptyList()
    }

    fun selectEnd(end: String?) {
        session = session?.copy(tip = end, hit = null, anchor = null, offset = 0, page = 0)
    }

    private suspend fun refresh() {
        sources = withContext(Dispatchers.IO) { store.sources() }
        revision++
        val s = session ?: return
        val newer = withContext(Dispatchers.IO) { store.versions(s.v.id) }
        if (newer.isEmpty()) {
            session = null
            prefs.edit().remove("conversation").apply()
        } else if (newer.none { it.key == s.v.key && it.source == s.v.source }) open(newer.first())
        else session = s.copy(v = newer.first { it.key == s.v.key })
    }

    fun open(v: Version, hit: Hit? = null) {
        opening?.cancel()
        opening =
            viewModelScope.launch {
                runCatching {
                        withContext(Dispatchers.IO) {
                            val t = store.tree(v)
                            val (saved, anchor, dy) = store.reading(v.id)
                            val node = hit?.node
                            val end =
                                if (node != null) t.endThrough(node)
                                else saved?.takeIf { it in t.byId } ?: t.defaultEnd
                            Session(
                                v,
                                t,
                                store.original(v),
                                end,
                                node ?: anchor,
                                if (node == null) dy else 0,
                                node,
                                hit?.page ?: 0,
                            )
                        }
                    }
                    .onSuccess {
                        session = it
                        prefs.edit().putString("conversation", v.id).apply()
                    }
                    .onFailure {
                        if (it !is CancellationException) notice = t(R.string.failed_read)
                    }
            }
    }

    private val readingWrites = Dispatchers.IO.limitedParallelism(1)

    fun savePosition(s: Session, node: String?, offset: Int) {
        viewModelScope.launch(readingWrites) { store.position(s.v.id, s.tip, node, offset) }
    }

    fun favorite(v: Version) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.favorite(v.id, !v.favorite) }
            refresh()
        }
    }

    fun remove(id: Long?) {
        if (worker?.isActive == true) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.remove(id) }
            refresh()
        }
    }

    fun cancelImport() {
        worker?.cancel()
    }

    fun importUris(uris: List<Uri>, folder: Uri? = null, replace: Long? = null) {
        if (worker?.isActive == true) return
        worker =
            viewModelScope.launch {
                errors = emptyList()
                progress.value = ImportStatus("", 0, 0, Step(Stage.DISCOVER))
                try {
                    ready.await()
                    val failures = mutableListOf<String>()
                    var successes = 0
                    var duplicates = 0
                    withContext(Dispatchers.IO) {
                        val selected =
                            if (folder != null) {
                                val pending = ArrayDeque<DocumentFile>()
                                pending.add(requireNotNull(DocumentFile.fromTreeUri(app, folder)))
                                val seen = hashSetOf<Uri>()
                                buildList {
                                    while (pending.isNotEmpty()) {
                                        ensureActive()
                                        val dir = pending.removeLast()
                                        if (!seen.add(dir.uri)) continue
                                        dir.listFiles().forEach {
                                            if (it.isDirectory) pending.add(it)
                                            else if (it.name?.matches(filePattern) == true)
                                                add(it.uri)
                                        }
                                    }
                                }
                            } else uris.distinct()
                        if (selected.isEmpty()) failures += t(R.string.none_found)
                        selected.forEachIndexed { index, uri ->
                            ensureActive()
                            var name = t(R.string.document)
                            try {
                                var bytes = 0L
                                app.contentResolver
                                    .query(
                                        uri,
                                        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                                        null,
                                        null,
                                        null,
                                    )
                                    ?.use {
                                        if (it.moveToFirst()) {
                                            name = it.getString(0) ?: name
                                            bytes = it.getLong(1)
                                        }
                                    }
                                val job = coroutineContext
                                var last = 0L
                                var stage = Stage.DISCOVER
                                val changed =
                                    app.contentResolver.openInputStream(uri)!!.use { input ->
                                        store.ingest(
                                            name,
                                            uri.toString(),
                                            bytes,
                                            input,
                                            replace,
                                            { job.ensureActive() },
                                        ) { step ->
                                            val now = SystemClock.elapsedRealtime()
                                            if (now - last > 100 || step.stage != stage) {
                                                progress.value =
                                                    ImportStatus(
                                                        name,
                                                        index + 1,
                                                        selected.size,
                                                        step,
                                                    )
                                                last = now
                                                stage = step.stage
                                            }
                                        }
                                    }
                                if (changed) successes++ else duplicates++
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                failures +=
                                    "$name · " +
                                        when (e) {
                                            is SecurityException -> t(R.string.denied)
                                            is android.database.sqlite.SQLiteFullException ->
                                                t(R.string.no_space)
                                            is PackageError -> t.issue(e.reason)
                                            is IOException ->
                                                if (e.message?.startsWith("JSON") == true)
                                                    t(R.string.bad_data)
                                                else t(R.string.io_error)
                                            is IllegalArgumentException,
                                            is IllegalStateException -> t(R.string.bad_data)
                                            else -> t(R.string.failure)
                                        }
                            }
                        }
                    }
                    errors = failures
                    notice =
                        t.plural(R.plurals.imports, successes) +
                            if (duplicates == 0) ""
                            else " · " + t.plural(R.plurals.duplicates, duplicates)
                } catch (e: CancellationException) {
                    notice = t(R.string.cancelled)
                } catch (e: Exception) {
                    errors = listOf(t(R.string.no_access))
                } finally {
                    withContext(NonCancellable) {
                        progress.value = null
                        refresh()
                    }
                }
            }
    }

    var pendingResource: Resource? = null

    fun finishResource(uri: Uri?) {
        val file = pendingResource?.file
        pendingResource = null
        if (uri == null || file == null) return
        viewModelScope.launch {
            notice =
                withContext(Dispatchers.IO) {
                    try {
                        if (store.isInput(uri.toString()))
                            return@withContext t(R.string.export_source)
                        file.inputStream().use { input ->
                            checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use {
                                input.copyTo(it, 65536)
                            }
                        }
                        t(R.string.export_done)
                    } catch (_: Exception) {
                        t(R.string.export_fail)
                    }
                }
        }
    }

    fun export(v: Version, ext: String, uri: Uri) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    check(!store.isInput(uri.toString()))
                    checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use {
                        store.export(v, ext, it)
                    }
                }
                notice = t(R.string.exported)
            } catch (e: Exception) {
                notice = t(R.string.export_fail)
            }
        }
    }

    fun copyBody(v: Version, n: Entry) =
        copy(t(R.string.message)) { out ->
            out.bufferedWriter().use { store.writeBody(v.key, n.id, it) }
        }

    fun copySpan(file: File, s: Span) =
        copy("JSON") { out -> JsonFile(file).use { j -> j.input(s).use { it.copyTo(out) } } }

    private fun copy(label: String, write: (OutputStream) -> Unit) {
        viewModelScope.launch {
            try {
                val clip =
                    withContext(Dispatchers.IO) {
                        val dir = File(app.cacheDir, "clipboard").apply { mkdirs() }
                        dir.listFiles()
                            ?.filter { System.currentTimeMillis() - it.lastModified() > 86400000 }
                            ?.forEach { it.delete() }
                        val f = File(dir, UUID.randomUUID().toString() + ".txt")
                        f.outputStream().buffered().use(write)
                        if (f.length() < 128 * 1024)
                            ClipData.newPlainText(label, f.readText()).also { f.delete() }
                        else
                            ClipData.newUri(
                                app.contentResolver,
                                label,
                                FileProvider.getUriForFile(app, "${app.packageName}.clipboard", f),
                            )
                    }
                (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(clip)
                notice =
                    if (clip.getItemAt(0).uri == null) t(R.string.copied)
                    else t(R.string.copied_uri)
            } catch (e: Exception) {
                notice = t(R.string.copy_error)
            }
        }
    }

    companion object {
        val filePattern = Regex("(?:conversations.*\\.json|.*\\.zip)", RegexOption.IGNORE_CASE)
    }
}
