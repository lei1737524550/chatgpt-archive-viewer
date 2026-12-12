@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.cain.archive

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import java.io.File
import kotlinx.coroutines.*

private val saveResource = staticCompositionLocalOf<(Resource) -> Unit> { error("No file picker") }

@Composable
fun ResourcePicker(vm: ArchiveModel, body: @Composable () -> Unit) {
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
            vm.finishResource(uri)
        }
    val t = LocalWords.current
    CompositionLocalProvider(
        saveResource provides
            { r ->
                vm.pendingResource = r
                val filename =
                    r.name
                        .substringAfterLast('/')
                        .substringAfterLast('\\')
                        .filter { !it.isISOControl() }
                        .take(200)
                        .ifBlank { t(R.string.attachment) }
                val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(r.mime)
                launcher.launch(
                    if (ext != null && filename.endsWith(".dat", true)) filename.dropLast(3) + ext
                    else filename
                )
            },
        content = body,
    )
}

@Composable
fun LinkDialog(link: Citation, dismiss: () -> Unit) {
    val t = LocalWords.current
    val ctx = LocalContext.current
    val url = webUrl(link.url) ?: return
    AlertDialog(
        onDismissRequest = dismiss,
        title = {
            Text(
                link.title?.takeIf { it.isNotBlank() } ?: t(R.string.link_source),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(url, Modifier.verticalScroll(rememberScrollState()))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    try {
                        ctx.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                .addCategory(Intent.CATEGORY_BROWSABLE)
                        )
                    } catch (_: Exception) {
                        android.widget.Toast.makeText(
                                ctx,
                                t(R.string.no_browser),
                                android.widget.Toast.LENGTH_SHORT,
                            )
                            .show()
                    }
                    dismiss()
                }
            ) {
                Text(t(R.string.open_link))
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(t(R.string.cancel)) } },
    )
}

@Composable
fun DisplayBody(
    vm: ArchiveModel,
    s: Session,
    n: Entry,
    txt: String,
    page: Int,
    count: Int,
    q: String,
) {
    val t = LocalWords.current
    val pieces by
        produceState<List<Piece>?>(null, s.v.key, n.id, page, txt, t) {
            value = null
            value =
                withContext(Dispatchers.IO) {
                    try {
                        val context = coroutineContext
                        val info =
                            JsonFile(s.file) { context.ensureActive() }
                                .use { Relations(it).message(n) }
                        displayPieces(info, txt, page == 0, count == 1, t(R.string.missing)) {
                            vm.store.resource(s.v.source, it)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        listOf(Piece.Body(preview(txt, t)))
                    }
                }
        }
    val data = pieces ?: return
    var limit by remember(n.id, page) { mutableIntStateOf(12) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (data.isEmpty()) Tag(t(R.string.unknown))
        data.take(limit).forEach {
            when (it) {
                is Piece.Body -> RichText(it.text, q, vm.threshold)
                is Piece.FilePart -> Attachment(it.data)
            }
        }
        if (data.size > limit) TextButton(onClick = { limit += 12 }) { Text(t(R.string.more)) }
    }
}

private val thumbnails =
    object :
        LruCache<String, Bitmap>(
            minOf(16 * 1024 * 1024, (Runtime.getRuntime().maxMemory() / 12).toInt())
        ) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
private val decoders = Dispatchers.IO.limitedParallelism(2)

internal fun decodeImage(file: File, full: Boolean): Bitmap? {
    val path = file.absolutePath
    if (!full)
        thumbnails.get(path)?.let {
            return it
        }
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, opts)
    val edge = maxOf(opts.outWidth, opts.outHeight)
    if (opts.outWidth <= 0 || opts.outHeight <= 0 || edge > 65000) return null
    val target = if (full) 2048 else 512
    while (edge / opts.inSampleSize.coerceAtLeast(1) > target) opts.inSampleSize =
        opts.inSampleSize.coerceAtLeast(1) * 2
    opts.inJustDecodeBounds = false
    return BitmapFactory.decodeFile(path, opts)?.also { if (!full) thumbnails.put(path, it) }
}

@Composable
private fun Photo(r: Resource, full: Boolean, modifier: Modifier) {
    val t = LocalWords.current
    var loaded by remember(r, full) { mutableStateOf(false) }
    val bitmap by
        produceState<Bitmap?>(null, r, full) {
            value =
                withContext(decoders) { runCatching { decodeImage(r.file!!, full) }.getOrNull() }
            loaded = true
        }
    Box(modifier, contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null)
            Image(
                image.asImageBitmap(),
                r.name.ifBlank { t(R.string.image) },
                if (full) Modifier.fillMaxSize()
                else
                    Modifier.fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .aspectRatio((image.width.toFloat() / image.height).coerceIn(0.45f, 3.5f)),
                contentScale = ContentScale.Fit,
            )
        else if (loaded) Text(t(R.string.decode_error), Modifier.padding(16.dp))
        else CircularProgressIndicator(Modifier.padding(16.dp))
    }
}

@Composable
private fun Attachment(r: Resource) {
    val t = LocalWords.current
    val save = saveResource.current
    var open by remember(r) { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            if (r.file != null && r.mime.startsWith("image/")) {
                Photo(
                    r,
                    false,
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable(
                        onClickLabel = t(R.string.preview)
                    ) {
                        open = true
                    },
                )
            }
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        r.name.ifBlank { t(R.string.attachment) },
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Tag(
                        listOfNotNull(
                                r.mime.takeIf { it.isNotBlank() },
                                if (r.file != null || r.size > 0) t.bytes(r.size) else null,
                                if (r.file == null) t(R.string.missing) else null,
                            )
                            .joinToString(" · ")
                    )
                }
                if (r.file != null)
                    TextButton(onClick = { save(r) }) { Text(t(R.string.export_original)) }
            }
        }
    }
    if (open)
        Dialog(
            onDismissRequest = { open = false },
            properties =
                DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            var scale by remember { mutableFloatStateOf(1f) }
            var pan by remember { mutableStateOf(Offset.Zero) }
            val transform = rememberTransformableState { factor, delta, _ ->
                scale = (scale * factor).coerceIn(1f, 8f)
                pan = if (scale == 1f) Offset.Zero else pan + delta
            }
            Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    Photo(
                        r,
                        true,
                        Modifier.fillMaxSize().transformable(transform).graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX =
                                pan.x.coerceIn(
                                    -size.width * (scale - 1) / 2,
                                    size.width * (scale - 1) / 2,
                                )
                            translationY =
                                pan.y.coerceIn(
                                    -size.height * (scale - 1) / 2,
                                    size.height * (scale - 1) / 2,
                                )
                        },
                    )
                    Row(
                        Modifier.align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = .64f)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Action(R.drawable.sym_close, t(R.string.close)) { open = false }
                        Text(
                            r.name,
                            Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(onClick = { save(r) }) {
                            Text(t(R.string.export_original), color = Color.White)
                        }
                    }
                }
            }
        }
}

@Composable
fun RelatedRows(vm: ArchiveModel, v: Version, target: String) {
    val related by
        produceState(emptyList<Related>(), v.source, target) {
            value = withContext(Dispatchers.IO) { vm.store.extras(v.source, target) }
        }
    val t = LocalWords.current
    var selected by remember { mutableStateOf<Related?>(null) }
    Column {
        for (r in related) {
            val name =
                t(
                    when (r.field) {
                        "summary" -> R.string.summary
                        "section" -> R.string.section
                        "group" -> R.string.group_label
                        "shared" -> R.string.shared
                        "feedback" -> R.string.feedback
                        else -> R.string.records
                    }
                )
            ListItem(
                headlineContent = { Text(name) },
                supportingContent = {
                    Text(r.label, maxLines = 6, overflow = TextOverflow.Ellipsis)
                },
                trailingContent = { Sym(R.drawable.sym_chevron_right) },
                modifier = Modifier.clickable { selected = r },
            )
        }
    }
    selected?.let { record ->
        val file by
            produceState<File?>(null, record) {
                value =
                    withContext(Dispatchers.IO) {
                        runCatching { File(vm.store.file(v.source), record.member.local) }
                            .getOrNull()
                    }
            }
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            Text(
                record.member.base,
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            file?.let { RawTree(vm, it, record.raw) }
        }
    }
}

@Composable
fun MessageExtras(vm: ArchiveModel, s: Session, n: Entry) {
    val info by
        produceState<MessageInfo?>(null, s.file, n.id) {
            value =
                withContext(Dispatchers.IO) {
                    runCatching { JsonFile(s.file).use { Relations(it).message(n) } }.getOrNull()
                }
        }
    val t = LocalWords.current
    var selected by remember { mutableStateOf<Citation?>(null) }
    var open by remember { mutableStateOf(false) }
    val data = info ?: return
    RelatedRows(vm, s.v, data.messageId ?: n.id)
    if (data.sources.isNotEmpty()) {
        TextButton(onClick = { open = !open }) {
            Text(t(R.string.search_sources) + " · " + t.num(data.sources.size))
        }
        if (open)
            Column {
                data.sources.take(100).forEach { src ->
                    TextButton(onClick = { selected = src }) {
                        Text(
                            src.title ?: src.url.orEmpty(),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
    }
    selected?.let { LinkDialog(it) { selected = null } }
}

@Composable
fun PackageSheet(vm: ArchiveModel, source: Source, dismiss: () -> Unit) {
    val t = LocalWords.current
    val save = saveResource.current
    var inspect by remember { mutableStateOf<Pair<File, Span>?>(null) }
    var assets by remember { mutableStateOf(false) }
    val data by
        produceState<Triple<File, List<Pair<Member, Int>>, List<Related>>?>(null, source.key) {
            value =
                withContext(Dispatchers.IO) {
                    runCatching {
                            Triple(
                                vm.store.file(source.key),
                                vm.store.packageFiles(source.key),
                                vm.store.extras(source.key, "@package"),
                            )
                        }
                        .getOrNull()
                }
        }
    ModalBottomSheet(onDismissRequest = dismiss) {
        val info = data ?: return@ModalBottomSheet
        val active = inspect
        if (assets) {
            AssetBrowser(vm, source) { assets = false }
        } else if (active != null) {
            Action(R.drawable.sym_arrow_back, t(R.string.package_info)) { inspect = null }
            RawTree(vm, active.first, active.second)
        } else
            LazyColumn(contentPadding = PaddingValues(18.dp)) {
                item {
                    Text(t(R.string.package_info), style = MaterialTheme.typography.headlineSmall)
                    Text(source.name)
                    Tag(
                        listOf(
                                t.plural(R.plurals.parts, source.parts),
                                t.plural(R.plurals.files, source.files),
                                t.plural(R.plurals.ignored, source.skipped),
                            )
                            .joinToString(" · ")
                    )
                    if (source.files > 0)
                        FilledTonalButton(onClick = { assets = true }) {
                            Text(t(R.string.view_assets))
                        }
                    info.third.forEach {
                        Text(
                            t(if (it.field == "html") R.string.html_title else R.string.manifest) +
                                " · " +
                                it.label
                        )
                    }
                }
                items(info.second) { (m, hits) ->
                    val f = File(info.first, m.local)
                    val scope = rememberCoroutineScope()
                    ListItem(
                        headlineContent = { Text(m.path) },
                        supportingContent = {
                            Tag(
                                t.bytes(m.bytes) +
                                    " · " +
                                    when {
                                        hits < 0 -> t(R.string.bad_data)
                                        hits == 0 -> t(R.string.unmatched)
                                        else -> t.plural(R.plurals.recognized, hits)
                                    }
                            )
                        },
                        trailingContent = {
                            TextButton(
                                onClick = { save(Resource(f, m.base, m.mime, m.bytes, m.local)) }
                            ) {
                                Text(t(R.string.export_original))
                            }
                        },
                        modifier =
                            Modifier.clickable(
                                enabled = m.mime == "application/json" && hits >= 0
                            ) {
                                scope.launch {
                                    inspect =
                                        withContext(Dispatchers.IO) {
                                            runCatching { f to JsonFile(f).use { it.root() } }
                                                .getOrNull()
                                        }
                                }
                            },
                    )
                }
            }
    }
}

@Composable
private fun ColumnScope.AssetBrowser(vm: ArchiveModel, source: Source, back: () -> Unit) {
    val t = LocalWords.current
    var query by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(0) }
    val files by
        produceState<List<Resource>?>(null, source.key, query, page) {
            value = null
            if (query.isNotBlank()) delay(180)
            value =
                withContext(Dispatchers.IO) {
                    runCatching { vm.store.mediaPage(source.key, query, page * 40) }
                        .getOrDefault(emptyList())
                }
        }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Action(R.drawable.sym_arrow_back, t(R.string.package_info), back)
        OutlinedTextField(
            query,
            {
                query = it.take(256)
                page = 0
            },
            Modifier.weight(1f),
            label = { Text(t(R.string.find_asset)) },
            singleLine = true,
        )
    }
    val itemsOnPage = files
    if (itemsOnPage == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else {
        key(page, query) {
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f, false),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (itemsOnPage.isEmpty()) item { Tag(t(R.string.no_assets)) }
                items(itemsOnPage.take(40), key = { it.id }) { Attachment(it) }
            }
        }
        if (page > 0 || itemsOnPage.size > 40)
            Row(
                Modifier.align(Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { page-- }, enabled = page > 0) { Text(t(R.string.previous)) }
                Tag(t.num(page + 1))
                TextButton(onClick = { page++ }, enabled = itemsOnPage.size > 40) {
                    Text(t(R.string.next))
                }
            }
    }
}
