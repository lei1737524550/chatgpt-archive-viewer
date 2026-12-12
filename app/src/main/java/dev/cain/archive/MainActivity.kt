@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
)

package dev.cain.archive

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.*
import kotlinx.coroutines.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: ArchiveModel = viewModel()
            val config = androidx.compose.ui.platform.LocalConfiguration.current
            val words = remember(config, vm.language) { Words.localized(this, vm.language) }
            CompositionLocalProvider(LocalWords provides words) {
                ArchiveTheme { ResourcePicker(vm) { ArchiveHome(vm) } }
            }
        }
    }
}

@Composable
private fun ArchiveTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val colors =
        when {
            Build.VERSION.SDK_INT >= 31 ->
                if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
            dark ->
                darkColorScheme(
                    primary = Color(0xffa4d0b5),
                    onPrimary = Color(0xff103823),
                    primaryContainer = Color(0xff254e39),
                    onPrimaryContainer = Color(0xffc0ecd0),
                    secondaryContainer = Color(0xff354b41),
                    onSecondaryContainer = Color(0xffcfe7d8),
                    surface = Color(0xff111511),
                    surfaceContainer = Color(0xff1d231f),
                    surfaceContainerLow = Color(0xff191e1b),
                    surfaceContainerHigh = Color(0xff282e29),
                )
            else ->
                lightColorScheme(
                    primary = Color(0xff34664a),
                    onPrimary = Color.White,
                    primaryContainer = Color(0xffc0eccd),
                    onPrimaryContainer = Color(0xff123820),
                    secondaryContainer = Color(0xffdceadd),
                    onSecondaryContainer = Color(0xff233b2c),
                    surface = Color(0xfff8faf5),
                    surfaceContainer = Color(0xffedf1ea),
                    surfaceContainerLow = Color(0xfff2f5ef),
                    surfaceContainerHigh = Color(0xffe4ebe3),
                )
        }
    MaterialExpressiveTheme(
        colorScheme = colors,
        typography = archiveTypography(),
        content = content,
    )
}

@Composable
fun Sym(res: Int, description: String? = null, size: Int = 24) {
    Icon(painterResource(res), description, Modifier.size(size.dp))
}

@Composable
fun Action(res: Int, label: String, click: () -> Unit) {
    IconButton(onClick = click) { Sym(res, label) }
}

@Composable
fun Tag(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun ArchiveHome(vm: ArchiveModel) {
    val t = LocalWords.current
    val scope = rememberCoroutineScope()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val snackbar = remember { SnackbarHostState() }
    var panel by rememberSaveable { mutableStateOf("") }
    var replace by rememberSaveable { mutableStateOf<Long?>(null) }
    var removal by remember { mutableStateOf<Source?>(null) }
    var selectedPackage by remember { mutableStateOf<Source?>(null) }
    var clear by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(Filter()) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var formats by remember { mutableStateOf(false) }
    var format by rememberSaveable { mutableStateOf("md") }
    var exportKey by rememberSaveable { mutableLongStateOf(0) }
    val export =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument(
                when (format) {
                    "json" -> "application/json"
                    "md" -> "text/markdown"
                    else -> "text/plain"
                }
            )
        ) {
            if (it != null)
                scope.launch {
                    withContext(Dispatchers.IO) { vm.store.one(exportKey) }
                        ?.let { v -> vm.export(v, format, it) }
                }
        }
    var pendingExport by remember { mutableStateOf(false) }
    LaunchedEffect(pendingExport) {
        if (pendingExport) {
            pendingExport = false
            export.launch(
                (vm.session?.v?.title.orEmpty().ifBlank { t(R.string.untitled) })
                    .replace(Regex("[/\\\\\\p{Cntrl}]"), "_")
                    .take(80) + "." + format
            )
        }
    }
    val files =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
            if (it.isNotEmpty()) vm.importUris(it)
        }
    val one =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            if (it != null && replace != null) vm.importUris(listOf(it), replace = replace)
            replace = null
        }
    val folder =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
            if (it != null) vm.importUris(emptyList(), folder = it)
        }
    val types = arrayOf("*/*")
    val status by vm.progress.collectAsState()
    LaunchedEffect(vm.notice) {
        vm.notice?.let {
            val msg = it
            vm.notice = null
            scope.launch { snackbar.showSnackbar(msg) }
        }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        val wide = maxWidth >= 740.dp || (maxWidth >= 560.dp && maxWidth > maxHeight)
        val railWidth =
            if (wide) (maxWidth * 0.36f).coerceIn(258.dp, 360.dp)
            else (maxWidth - 28.dp).coerceAtMost(390.dp)
        val browse: () -> Unit = { if (!wide) scope.launch { drawer.open() } }
        val search: () -> Unit = {
            searching = true
            browse()
        }
        val nav: @Composable () -> Unit = {
            ArchiveDrawer(
                vm,
                filter,
                { filter = it },
                searching,
                { searching = it },
                { panel = "filter" },
                { files.launch(types) },
                { folder.launch(null) },
                { panel = "files" },
                status,
                { hit ->
                    vm.open(hit.version, hit)
                    if (!wide) scope.launch { drawer.close() }
                },
            )
        }
        val main: @Composable () -> Unit = {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!wide) Action(R.drawable.sym_menu, t(R.string.menu), browse)
                    Text(
                        t(R.string.app_name),
                        Modifier.weight(1f).padding(start = 8.dp),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Action(R.drawable.sym_search, t(R.string.search), search)
                    Action(R.drawable.sym_settings, t(R.string.settings), { panel = "settings" })
                }
                if (status != null && (!wide && drawer.isClosed))
                    ProgressStrip(status!!, vm::cancelImport)
                val session = vm.session
                if (session == null) {
                    Column(
                        Modifier.fillMaxSize().padding(horizontal = 30.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.Start,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(18.dp, 36.dp, 18.dp, 18.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                                Sym(R.drawable.sym_archive, null, 36)
                            }
                        }
                        Spacer(Modifier.height(24.dp))
                        Text(
                            if (vm.sources.isEmpty()) t(R.string.import_title)
                            else t(R.string.choose),
                            style = MaterialTheme.typography.headlineLarge,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (vm.sources.isEmpty()) t(R.string.intro) else t(R.string.resume),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(24.dp))
                        if (vm.sources.isEmpty()) {
                            Button(onClick = { files.launch(types) }) {
                                Sym(R.drawable.sym_upload_file, null, 20)
                                Spacer(Modifier.width(8.dp))
                                Text(t(R.string.pick))
                            }
                            TextButton(onClick = { folder.launch(null) }) {
                                Text(t(R.string.folder))
                            }
                        } else
                            FilledTonalButton(onClick = { if (wide) search() else browse() }) {
                                Text(
                                    if (wide) t(R.string.search_conversations)
                                    else t(R.string.browse)
                                )
                            }
                    }
                } else
                    key(session.v.key, session.v.source) {
                        Reader(vm, session, filter.query, { formats = true })
                    }
            }
        }
        if (wide)
            Row(Modifier.fillMaxSize()) {
                Surface(
                    Modifier.width(railWidth).fillMaxHeight(),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    nav()
                }
                Box(Modifier.weight(1f)) { main() }
            }
        else
            ModalNavigationDrawer(
                drawerState = drawer,
                drawerContent = {
                    ModalDrawerSheet(
                        Modifier.width(railWidth),
                        windowInsets = WindowInsets(0, 0, 0, 0),
                    ) {
                        nav()
                    }
                },
            ) {
                main()
            }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    if (panel == "settings") {
        var field by remember { mutableStateOf(vm.threshold.toString()) }
        AlertDialog(
            onDismissRequest = { panel = "" },
            title = { Text(t(R.string.settings)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        t(R.string.language),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    for ((lang, id) in
                        listOf(
                            "" to R.string.automatic,
                            "zh" to R.string.chinese,
                            "en" to R.string.english,
                        )) {
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(role = androidx.compose.ui.semantics.Role.RadioButton) {
                                    vm.switchLanguage(lang)
                                    // Close the transient window. The reader and its state stay
                                    // mounted.
                                    panel = ""
                                }
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(vm.language == lang, null)
                            Text(t(id), Modifier.padding(start = 12.dp))
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        field,
                        { field = it.filter(Char::isDigit).take(6) },
                        label = { Text(t(R.string.collapse_limit)) },
                        supportingText = { Text(t(R.string.range)) },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = field.toIntOrNull() in 80..100000,
                    onClick = {
                        vm.setLimit(field.toInt())
                        panel = ""
                    },
                ) {
                    Text(t(R.string.save))
                }
            },
            dismissButton = { TextButton(onClick = { panel = "" }) { Text(t(R.string.cancel)) } },
        )
    }
    if (panel == "filter")
        Filters(
            vm,
            filter,
            {
                filter = it
                panel = ""
            },
            { panel = "" },
        )
    selectedPackage?.let { PackageSheet(vm, it) { selectedPackage = null } }
    if (panel == "files" && selectedPackage == null)
        ModalBottomSheet(onDismissRequest = { panel = "" }) {
            Text(
                t(R.string.sources),
                Modifier.padding(horizontal = 24.dp),
                style = MaterialTheme.typography.headlineSmall,
            )
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f, false),
                contentPadding = PaddingValues(12.dp),
            ) {
                items(vm.sources, key = { it.key }) { s ->
                    ListItem(
                        modifier = Modifier.clickable(enabled = s.isZip) { selectedPackage = s },
                        headlineContent = {
                            Text(s.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = {
                            Text(
                                t(R.string.imported) +
                                    " · " +
                                    t.bytes(s.bytes) +
                                    "\n" +
                                    t.plural(R.plurals.conversations, s.count) +
                                    " · " +
                                    t.plural(R.plurals.messages, s.messages) +
                                    if (s.isZip)
                                        "\n" +
                                            t.plural(R.plurals.parts, s.parts) +
                                            " · " +
                                            t.plural(R.plurals.files, s.files) +
                                            "\n" +
                                            t(R.string.package_info) +
                                            " ›"
                                    else ""
                            )
                        },
                        trailingContent = {
                            Row {
                                if (status == null) {
                                    Action(R.drawable.sym_sync, t(R.string.replace, s.name)) {
                                        replace = s.key
                                        one.launch(types)
                                    }
                                    Action(
                                        R.drawable.sym_delete_outline,
                                        t(R.string.remove, s.name),
                                    ) {
                                        removal = s
                                    }
                                }
                            }
                        },
                    )
                }
            }
            Row(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
                TextButton(onClick = { files.launch(types) }, enabled = status == null) {
                    Text(t(R.string.add))
                }
                TextButton(
                    onClick = { clear = true },
                    enabled = vm.sources.isNotEmpty() && status == null,
                ) {
                    Text(t(R.string.clear))
                }
            }
        }
    if (removal != null || clear)
        AlertDialog(
            onDismissRequest = {
                removal = null
                clear = false
            },
            title = {
                Text(if (clear) t(R.string.clear_question) else t(R.string.remove_question))
            },
            text = {
                Text(
                    if (clear) t(R.string.clear_copy)
                    else t(R.string.remove_copy, removal?.name.orEmpty())
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.remove(if (clear) null else removal?.key)
                        removal = null
                        clear = false
                    }
                ) {
                    Text(t(R.string.confirm_delete))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        removal = null
                        clear = false
                    }
                ) {
                    Text(t(R.string.cancel))
                }
            },
        )
    if (formats)
        AlertDialog(
            onDismissRequest = { formats = false },
            title = { Text(t(R.string.export_full)) },
            text = {
                Column {
                    Text(t(R.string.export_info))
                    for ((ext, label) in
                        listOf(
                            "md" to t(R.string.markdown),
                            "txt" to t(R.string.plain),
                            "json" to t(R.string.raw),
                        )) TextButton(
                        onClick = {
                            exportKey = vm.session!!.v.key
                            format = ext
                            formats = false
                            pendingExport = true
                        }
                    ) {
                        Text(label)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { formats = false }) { Text(t(R.string.close)) }
            },
        )
    if (vm.errors.isNotEmpty())
        AlertDialog(
            onDismissRequest = vm::clearErrors,
            title = { Text(t(R.string.import_log)) },
            text = {
                LazyColumn { items(vm.errors) { Text(it, Modifier.padding(vertical = 4.dp)) } }
            },
            confirmButton = { TextButton(onClick = vm::clearErrors) { Text(t(R.string.close)) } },
        )
}

@Composable
fun ProgressStrip(s: ImportStatus, cancel: () -> Unit) {
    val t = LocalWords.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    s.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelLarge,
                )
                val step = s.step
                Tag(
                    buildList {
                            if (s.total > 1) add(t.num(s.index) + "/" + t.num(s.total))
                            add(t.stage(step.stage))
                            if (step.items > 0) add(t.num(step.item) + "/" + t.num(step.items))
                            if (step.stage == Stage.INDEX)
                                add(t.plural(R.plurals.conversations, step.conversations))
                            if (step.size > 0) add(t.bytes(step.done) + " / " + t.bytes(step.size))
                        }
                        .joinToString(" · ")
                )
                if (step.member.isNotBlank())
                    Text(
                        step.member,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                    )
            }
            TextButton(onClick = cancel) { Text(t(R.string.cancel)) }
        }
        if (s.step.size > 0)
            LinearProgressIndicator(
                progress = { (s.step.done.toFloat() / s.step.size).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        else LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
fun ArchiveDrawer(
    vm: ArchiveModel,
    f: Filter,
    change: (Filter) -> Unit,
    searching: Boolean,
    search: (Boolean) -> Unit,
    filters: () -> Unit,
    files: () -> Unit,
    folder: () -> Unit,
    manage: () -> Unit,
    status: ImportStatus?,
    open: (Hit) -> Unit,
) {
    val t = LocalWords.current
    var limit by remember(f) { mutableIntStateOf(60) }
    var hits by remember { mutableStateOf<List<Hit>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    val list = rememberLazyListState()
    LaunchedEffect(f, limit, vm.revision) {
        loading = true
        delay(if (f.query.isBlank()) 0 else 180)
        hits = withContext(Dispatchers.IO) { vm.store.search(f, limit + 1) }
        loading = false
    }
    LaunchedEffect(f) { list.scrollToItem(0) }
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                t(R.string.mine),
                Modifier.weight(1f).padding(start = 6.dp),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Medium,
            )
            Action(R.drawable.sym_folder_open, t(R.string.manage), manage)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilledTonalButton(
                onClick = files,
                enabled = status == null,
                modifier = Modifier.weight(1f),
            ) {
                Sym(R.drawable.sym_upload_file, null, 18)
                Spacer(Modifier.width(6.dp))
                Text(t(R.string.import_file))
            }
            FilledTonalIconButton(onClick = folder, enabled = status == null) {
                Sym(R.drawable.sym_folder, t(R.string.import_folder))
            }
        }
        if (status != null) ProgressStrip(status, vm::cancelImport)
        Spacer(Modifier.height(12.dp))
        if (searching || f.query.isNotBlank())
            OutlinedTextField(
                f.query,
                { change(f.copy(query = it.take(256))) },
                Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text(t(R.string.hint)) },
                shape = CircleShape,
                leadingIcon = { Sym(R.drawable.sym_search) },
                trailingIcon = {
                    Action(R.drawable.sym_close, t(R.string.close_search)) {
                        change(f.copy(query = ""))
                        search(false)
                    }
                },
            )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (f.query.isBlank()) t(R.string.history) else t(R.string.results),
                Modifier.weight(1f).padding(start = 6.dp),
                style = MaterialTheme.typography.titleSmall,
            )
            if (!searching)
                Action(R.drawable.sym_search, t(R.string.search_archive)) { search(true) }
            Action(R.drawable.sym_tune, t(R.string.filters), filters)
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(hits.take(limit), key = { it.version.key.toString() + "/" + it.node }) { h ->
                val v = h.version
                val selected = vm.session?.v?.key == v.key
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.secondaryContainer
                            else Color.Transparent
                        )
                        .clickable { open(h) }
                        .padding(horizontal = 13.dp, vertical = 11.dp)
                ) {
                    Text(
                        highlight(v.title.ifBlank { t(R.string.untitled) }, f.query),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (h.snippet.isNotBlank())
                        Text(
                            highlight(preview(h.snippet, t), f.query),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    Tag(
                        (if (f.created) t(R.string.created) else t(R.string.updated)) +
                            " " +
                            t.stamp(if (f.created) v.created else v.updated) +
                            " · " +
                            t.plural(R.plurals.messages, v.count)
                    )
                }
            }
            if (hits.size > limit)
                item { TextButton(onClick = { limit += 60 }) { Text(t(R.string.more)) } }
            if (hits.isEmpty() && !loading)
                item {
                    Text(
                        if (vm.sources.isEmpty()) t(R.string.no_import) else t(R.string.no_matches),
                        Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
        }
    }
}
