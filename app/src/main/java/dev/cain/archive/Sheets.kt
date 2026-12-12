@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package dev.cain.archive

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.*

private fun isoDate(epoch: Double) =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date((epoch * 1000).toLong()))

private fun day(input: String, end: Boolean): Long? {
    if (input.isBlank()) return null
    require(input.matches(Regex("\\d{4}-\\d{2}-\\d{2}")))
    val df = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
    val c = Calendar.getInstance().apply { time = requireNotNull(df.parse(input)) }
    if (end) c.add(Calendar.DATE, 1)
    return c.timeInMillis / 1000
}

@Composable
fun Filters(vm: ArchiveModel, original: Filter, apply: (Filter) -> Unit, dismiss: () -> Unit) {
    val t = LocalWords.current
    var f by remember { mutableStateOf(original) }
    var from by remember { mutableStateOf(f.since?.let { isoDate(it.toDouble()) }.orEmpty()) }
    var to by remember { mutableStateOf(f.until?.let { isoDate(it.toDouble() - 1) }.orEmpty()) }
    var error by remember { mutableStateOf(false) }
    val models by
        produceState(emptyList<String>()) {
            value = withContext(Dispatchers.IO) { vm.store.options("model") }
        }
    val roles by
        produceState(emptyList<String>()) {
            value = withContext(Dispatchers.IO) { vm.store.options("role") }
        }
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(t(R.string.filters), style = MaterialTheme.typography.headlineSmall)
            Tag(t(R.string.date_hint))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    !f.created,
                    { f = f.copy(created = false) },
                    { Text(t(R.string.recent)) },
                )
                FilterChip(f.created, { f = f.copy(created = true) }, { Text(t(R.string.newest)) })
                FilterChip(
                    f.favorites,
                    { f = f.copy(favorites = !f.favorites) },
                    { Text(t(R.string.starred)) },
                )
                FilterChip(
                    f.titleOnly,
                    { f = f.copy(titleOnly = !f.titleOnly) },
                    { Text(t(R.string.titles)) },
                )
            }
            Choice(
                t(R.string.model),
                f.model.ifBlank { t(R.string.any_item) },
                listOf("") + models,
                { it.ifBlank { t(R.string.any_item) } },
            ) {
                f = f.copy(model = it)
            }
            Choice(
                t(R.string.role),
                t.role(f.role).ifBlank { t(R.string.any_item) },
                listOf("") + roles,
                { t.role(it).ifBlank { t(R.string.any_item) } },
            ) {
                f = f.copy(role = it)
            }
            val sources = vm.sources
            Choice(
                t(R.string.sources),
                sources.find { it.key == f.source }?.name ?: t(R.string.any_item),
                listOf(0L) + sources.map { it.key },
                { id -> sources.find { it.key == id }?.name ?: t(R.string.any_item) },
            ) {
                f = f.copy(source = it)
            }
            OutlinedTextField(
                from,
                { from = it },
                label = { Text(t(R.string.start)) },
                placeholder = { Text(t(R.string.date_mask)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                to,
                { to = it },
                label = { Text(t(R.string.end)) },
                placeholder = { Text(t(R.string.date_mask)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (error) Text(t(R.string.check_date), color = MaterialTheme.colorScheme.error)
            Row(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = { apply(Filter(query = f.query)) }) { Text(t(R.string.reset)) }
                Button(
                    onClick = {
                        try {
                            val a = day(from, false)
                            val b = day(to, true)
                            require(a == null || b == null || a < b)
                            apply(f.copy(since = a, until = b))
                        } catch (e: Exception) {
                            error = true
                        }
                    }
                ) {
                    Text(t(R.string.apply))
                }
            }
        }
    }
}

@Composable
private fun <T> Choice(
    label: String,
    current: String,
    items: List<T>,
    title: (T) -> String,
    set: (T) -> Unit,
) {
    var show by remember { mutableStateOf(false) }
    Box {
        ListItem(
            headlineContent = { Text(label) },
            supportingContent = { Text(current) },
            trailingContent = { Sym(R.drawable.sym_expand_more) },
            modifier = Modifier.clickable { show = true },
        )
        DropdownMenu(show, { show = false }, modifier = Modifier.heightIn(max = 320.dp)) {
            items.forEach {
                DropdownMenuItem(
                    { Text(title(it)) },
                    {
                        show = false
                        set(it)
                    },
                )
            }
        }
    }
}

data class Detail(val name: String, val span: Span?, val preview: String)

private fun details(t: Words, j: JsonFile, n: Entry): List<Detail> {
    val node = j.fields(n.raw, "message", "parent")
    val m =
        j.fields(node["message"], "id", "create_time", "content", "metadata", "recipient", "author")
    val metaKeys =
        arrayOf(
            "model_slug",
            "finished_duration_sec",
            "reasoning_duration_secs",
            "reasoning_duration_seconds",
            "reasoning_time_seconds",
            "thinking_duration",
            "duration_seconds",
            "reasoning_summary",
            "aggregate_result",
            "tool_calls",
            "invoked_plugin",
            "search_result_groups",
            "content_references",
            "citations",
            "attachments",
            "tool_icons",
            "search_queries",
            "reasoning_status",
        )
    val md = j.fields(m["metadata"], *metaKeys)
    val ct = j.fields(m["content"], "parts", "text", "thoughts", "content", "summary")
    fun field(label: String, v: Span?, hint: String? = null) =
        Detail(
            label,
            v,
            hint
                ?: if (v == null || v.kind == 'n') t(R.string.absent)
                else
                    j.scalar(v, 160)
                        ?: "${if(v.kind=='{')t(R.string.object_label) else t(R.string.array_label)} · ${t.bytes(v.size)}",
        )
    return buildList {
        add(field(t(R.string.model_slug), md["model_slug"]))
        add(
            field(
                if (n.role == "user") t(R.string.sent) else t(R.string.generated),
                m["create_time"],
                t.stamp(n.time, true),
            )
        )
        add(field(t(R.string.message_id), m["id"]))
        add(field(t(R.string.parent_id), node["parent"]))
        if (n.role == "user") {
            add(field(t(R.string.input), ct["parts"] ?: ct["text"]))
            add(field(t(R.string.attachments), md["attachments"]))
        } else {
            val duration =
                md.entries.firstOrNull {
                    it.key in
                        setOf(
                            "finished_duration_sec",
                            "reasoning_duration_secs",
                            "reasoning_duration_seconds",
                            "reasoning_time_seconds",
                            "thinking_duration",
                        )
                }
            add(
                field(
                    t(R.string.duration) + (duration?.let { " · " + it.key } ?: ""),
                    duration?.value,
                )
            )
            add(
                field(
                    t(R.string.reasoned),
                    md["reasoning_summary"]
                        ?: ct["thoughts"]
                        ?: ct["summary"]
                        ?: ct["content"]?.takeIf { n.type == "reasoning_recap" },
                )
            )
            add(
                field(
                    t(R.string.tool_calls),
                    md["tool_calls"]
                        ?: md["invoked_plugin"]
                        ?: m["content"]?.takeIf { t.role(n) == t(R.string.tools) },
                )
            )
            if (m["recipient"] != null) add(field(t(R.string.recipient), m["recipient"]))
            add(field(t(R.string.search_sources), md["search_result_groups"]))
            add(field(t(R.string.citations), md["content_references"] ?: md["citations"]))
        }
        add(field(t(R.string.content), m["content"]))
        add(field(t(R.string.metadata), m["metadata"]))
        add(field(t(R.string.node), n.raw))
    }
}

@Composable
fun MetadataSheet(vm: ArchiveModel, s: Session, n: Entry, dismiss: () -> Unit) {
    val t = LocalWords.current
    var inspect by remember { mutableStateOf<Detail?>(null) }
    val data by
        produceState<List<Detail>?>(null, n.id, t) {
            value =
                withContext(Dispatchers.IO) {
                    try {
                        JsonFile(s.file).use { details(t, it, n) }
                    } catch (_: java.io.IOException) {
                        emptyList()
                    }
                }
        }
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.92f)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (inspect != null)
                    Action(R.drawable.sym_arrow_back, t(R.string.back)) { inspect = null }
                Text(
                    inspect?.name ?: "${t.role(n)} · ${t(R.string.message_data)}",
                    Modifier.weight(1f).padding(start = 6.dp),
                    style = MaterialTheme.typography.titleLarge,
                )
                Action(R.drawable.sym_close, t(R.string.close_panel), dismiss)
            }
            val d = inspect
            if (d?.span != null) key(d.span) { RawTree(vm, s.file, d.span) }
            else if (data == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else
                LazyColumn(contentPadding = PaddingValues(12.dp)) {
                    item { MessageExtras(vm, s, n) }
                    items(data!!) { v ->
                        ListItem(
                            headlineContent = {
                                Text(v.name, style = MaterialTheme.typography.labelLarge)
                            },
                            supportingContent = {
                                Text(v.preview, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            },
                            trailingContent = {
                                if (v.span != null) Sym(R.drawable.sym_chevron_right)
                            },
                            modifier = Modifier.clickable(enabled = v.span != null) { inspect = v },
                        )
                    }
                }
        }
    }
}

private data class JsonLine(
    val key: String,
    val span: Span,
    val depth: Int,
    val sample: String,
    val open: Boolean,
)

private fun lines(
    t: Words,
    j: JsonFile,
    root: Span,
    all: Boolean,
    flipped: Set<Long>,
    q: String,
    page: Int,
): List<JsonLine> {
    val result = ArrayList<JsonLine>()
    var seen = 0
    val first = page * 90
    fun walk(k: String, s: Span, depth: Int, path: String): Boolean {
        val expanded = if (s.start in flipped) !(all || depth == 0) else all || depth == 0
        val search = q.isNotBlank()
        val match = !search || k.contains(q, true)
        if (match && seen++ >= first) {
            val sample =
                if (s.container) (if (s.kind == '{') "{…}" else "[…]") + " · " + t.bytes(s.size)
                else j.scalar(s, 190) ?: "null"
            result += JsonLine(if (search) path else k, s, depth, sample, expanded)
            if (result.size >= 91) return false
        }
        if (s.container && (expanded || search)) {
            var more = true
            j.children(s) { name, v ->
                more = walk(name, v, depth + 1, if (search) "$path/$name" else "")
                more
            }
            if (!more) return false
        }
        return true
    }
    walk("JSON", root, 0, "")
    return result
}

@Composable
fun ColumnScope.RawTree(vm: ArchiveModel, file: File, root: Span) {
    val t = LocalWords.current
    var q by remember { mutableStateOf("") }
    var all by remember { mutableStateOf(false) }
    var flipped by remember { mutableStateOf(emptySet<Long>()) }
    var page by remember { mutableIntStateOf(0) }
    var scalar by remember { mutableStateOf<Span?>(null) }
    val data by
        produceState<List<JsonLine>?>(null, q, all, flipped, page, t) {
            value = null
            delay(if (q.isBlank()) 0 else 150)
            value =
                withContext(Dispatchers.IO) {
                    val context = coroutineContext
                    try {
                        JsonFile(file) { context.ensureActive() }
                            .use { lines(t, it, root, all, flipped, q, page) }
                    } catch (_: java.io.IOException) {
                        emptyList()
                    }
                }
        }
    OutlinedTextField(
        q,
        {
            q = it
            page = 0
        },
        Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        label = { Text(t(R.string.key_search)) },
        singleLine = true,
        leadingIcon = { Sym(R.drawable.sym_search) },
    )
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Action(R.drawable.sym_unfold_more, t(R.string.open_fields)) {
            all = true
            flipped = emptySet()
            page = 0
        }
        Action(R.drawable.sym_unfold_less, t(R.string.fold_fields)) {
            all = false
            flipped = setOf(root.start)
            page = 0
        }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { vm.copySpan(file, root) }) { Text(t(R.string.copy_json)) }
    }
    val entries = data
    if (entries == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else {
        LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(10.dp)) {
            items(entries.take(90), key = { it.span.start }) { r ->
                val indent = if (q.isBlank()) (r.depth.coerceAtMost(5) * 10).dp else 0.dp
                Row(
                    Modifier.fillMaxWidth().padding(start = indent).clickable {
                        if (r.span.container) {
                            flipped =
                                if (r.span.start in flipped) flipped - r.span.start
                                else flipped + r.span.start
                        } else scalar = r.span
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (r.span.container)
                        Sym(
                            if (r.open) R.drawable.sym_expand_more
                            else R.drawable.sym_chevron_right,
                            null,
                            18,
                        )
                    Column(Modifier.weight(1f).padding(6.dp)) {
                        Text(
                            highlight(r.key, q),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            r.sample,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            color =
                                when (r.span.kind) {
                                    '"' -> MaterialTheme.colorScheme.tertiary
                                    'n',
                                    't',
                                    'f' -> MaterialTheme.colorScheme.secondary
                                    else -> MaterialTheme.colorScheme.onSurface
                                },
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Action(R.drawable.sym_content_copy, t(R.string.copy_key, r.key)) {
                        vm.copySpan(file, r.span)
                    }
                }
            }
            if (entries.isEmpty()) item { Text(t(R.string.no_fields), Modifier.padding(12.dp)) }
        }
        if (page > 0 || entries.size > 90)
            Row(
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(enabled = page > 0, onClick = { page-- }) { Text(t(R.string.previous)) }
                Tag(t.num(page + 1))
                TextButton(enabled = entries.size > 90, onClick = { page++ }) {
                    Text(t(R.string.next))
                }
            }
    }
    scalar?.let { sp ->
        var index by remember { mutableIntStateOf(0) }
        val part by
            produceState<Pair<String, Boolean>?>(null, index) {
                value =
                    withContext(Dispatchers.IO) {
                        JsonFile(file).use { j ->
                            var counter = 0
                            var text = ""
                            var more = false
                            j.chunks(sp) {
                                if (counter == index) text = it
                                if (counter > index) more = true
                                counter++
                                !more
                            }
                            text to more
                        }
                    }
            }
        AlertDialog(
            onDismissRequest = { scalar = null },
            title = { Text(t(R.string.value)) },
            text = {
                Column {
                    Box(Modifier.weight(1f, false).verticalScroll(rememberScrollState())) {
                        Text(part?.first.orEmpty(), fontFamily = FontFamily.Monospace)
                    }
                    Row {
                        if (index > 0)
                            TextButton(onClick = { index-- }) { Text(t(R.string.prev_part)) }
                        if (part?.second == true)
                            TextButton(onClick = { index++ }) { Text(t(R.string.next_part)) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { scalar = null }) { Text(t(R.string.close)) } },
            dismissButton = {
                TextButton(onClick = { vm.copySpan(file, sp) }) { Text(t(R.string.copy)) }
            },
        )
    }
}
