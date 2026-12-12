@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.cain.archive

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@Composable
fun Reader(vm: ArchiveModel, s: Session, query: String, export: () -> Unit) {
    val t = LocalWords.current
    var aux by rememberSaveable { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<Entry?>(null) }
    var branches by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var all by remember(s.tip, s.hit) { mutableStateOf<Boolean?>(null) }
    val overrides = remember(s.tip, s.hit) { mutableStateMapOf<String, Boolean>() }
    val rounds = remember(s.tip, s.hit) { mutableStateMapOf<String, Boolean>() }
    val path = remember(s.tree, s.tip) { s.tree.path(s.tip) }
    val turnLengths =
        remember(path) {
            val sizes = mutableMapOf<String, Long>()
            var turn: String? = null
            for (entry in path) {
                if (entry.role == "user" && !entry.auxiliary) turn = entry.id
                if (turn != null && !entry.auxiliary)
                    sizes[turn] = (sizes[turn] ?: 0L) + entry.chars
            }
            sizes
        }
    val items =
        remember(path, aux, s.hit, rounds.toMap()) {
            buildList {
                var parentRound: String? = null
                for (n in path) {
                    if (n.role == null) continue
                    if (n.role == "user" && !n.auxiliary) parentRound = n.id
                    if (n.id != parentRound && rounds[parentRound] == true) continue
                    if (!n.auxiliary || aux || n.id == s.hit) add(n)
                }
            }
        }
    val branchesAvailable =
        remember(s.tree) {
            (listOfNotNull(s.tree.defaultEnd) + s.tree.leaves.map { it.id }).distinct()
        }
    val list = rememberLazyListState()
    var ready by remember(s.v.key, s.tip, s.hit, s.anchor) { mutableStateOf(false) }
    LaunchedEffect(s.v.key, s.tip, s.hit, s.anchor, s.page) {
        val i = items.indexOfFirst { it.id == s.anchor }
        list.scrollToItem(i.coerceAtLeast(0), if (i < 0) 0 else s.offset)
        ready = true
    }
    val latest by rememberUpdatedState(items)
    LaunchedEffect(s.v.key, s.tip, ready) {
        if (ready)
            snapshotFlow {
                    val i = list.firstVisibleItemIndex
                    latest.getOrNull(i)?.id to list.firstVisibleItemScrollOffset
                }
                .distinctUntilChanged()
                .collectLatest { (id, offset) ->
                    if (id != null && !list.isScrollInProgress) vm.savePosition(s, id, offset)
                    else if (id != null) {
                        delay(150)
                        vm.savePosition(s, id, offset)
                    }
                }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).clickable { info = true }) {
                Text(
                    s.v.title.ifBlank { t(R.string.untitled) },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Tag("${t.stamp(s.v.updated)} · ${t.plural(R.plurals.messages,s.v.count)}")
            }
            Action(
                if (s.v.favorite) R.drawable.sym_bookmark else R.drawable.sym_bookmark_border,
                t(R.string.fav),
            ) {
                vm.favorite(s.v)
            }
            Box {
                Action(R.drawable.sym_more_vert, t(R.string.conversation_actions)) { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    fun close(action: () -> Unit) {
                        menu = false
                        action()
                    }
                    DropdownMenuItem({ Text(t(R.string.details)) }, { close { info = true } })
                    DropdownMenuItem(
                        { Text(t(R.string.branches_count, t.num(branchesAvailable.size))) },
                        { close { branches = true } },
                    )
                    DropdownMenuItem(
                        { Text(if (aux) t(R.string.hide_aux) else t(R.string.show_aux)) },
                        { close { aux = !aux } },
                    )
                    DropdownMenuItem(
                        { Text(t(R.string.open_messages)) },
                        {
                            close {
                                all = true
                                overrides.clear()
                                rounds.clear()
                                aux = true
                            }
                        },
                    )
                    DropdownMenuItem(
                        { Text(t(R.string.fold_messages)) },
                        {
                            close {
                                all = false
                                overrides.clear()
                                rounds.clear()
                            }
                        },
                    )
                    DropdownMenuItem({ Text(t(R.string.export_full)) }, { close(export) })
                }
            }
        }
        if (branchesAvailable.size > 1)
            TextButton(onClick = { branches = true }, modifier = Modifier.padding(start = 12.dp)) {
                Sym(R.drawable.sym_device_hub, null, 16)
                Text(
                    "  ${if(s.tip==s.tree.defaultEnd)t(R.string.active) else t(R.string.history_branch)} · ${t.plural(R.plurals.choices,branchesAvailable.size)}"
                )
            }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f))
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(items, key = { it.id }) { n ->
                val roundFold = rounds[n.id] == true
                val open =
                    overrides[n.id]
                        ?: all
                        ?: (n.id == s.hit || (!n.auxiliary && n.chars <= vm.threshold))
                Message(
                    vm,
                    s,
                    n,
                    open && !roundFold,
                    roundFold,
                    turnLengths[n.id] ?: n.chars.toLong(),
                    query,
                    { if (roundFold) rounds[n.id] = false else overrides[n.id] = !open },
                    { rounds[n.id] = !roundFold },
                    { chosen = n },
                )
            }
        }
    }
    chosen?.let { MetadataSheet(vm, s, it) { chosen = null } }
    if (branches)
        ModalBottomSheet(onDismissRequest = { branches = false }) {
            Text(
                t(R.string.branches),
                Modifier.padding(horizontal = 24.dp),
                style = MaterialTheme.typography.headlineSmall,
            )
            LazyColumn(contentPadding = PaddingValues(12.dp)) {
                itemsIndexed(branchesAvailable) { i, id ->
                    val n = s.tree.byId[id]
                    ListItem(
                        headlineContent = {
                            Text(
                                if (id == s.tree.defaultEnd) t(R.string.active)
                                else t(R.string.history_branch) + " " + t.num(i + 1)
                            )
                        },
                        supportingContent = {
                            Text(
                                preview(n?.preview.orEmpty(), t).ifBlank { id },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingContent = { RadioButton(s.tip == id, null) },
                        modifier =
                            Modifier.clickable {
                                vm.selectEnd(id)
                                branches = false
                            },
                    )
                }
            }
        }
    if (info)
        ModalBottomSheet(onDismissRequest = { info = false }) {
            val versions by
                produceState(emptyList<Version>(), s.v.key, vm.revision) {
                    value = withContext(Dispatchers.IO) { vm.store.versions(s.v.id) }
                }
            LazyColumn(
                contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Text(
                        s.v.title.ifBlank { t(R.string.untitled) },
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(t(R.string.created) + "  " + t.stamp(s.v.created, true))
                    Text(t(R.string.updated) + "  " + t.stamp(s.v.updated, true))
                    Tag("${t.plural(R.plurals.messages,s.v.count)} · ${s.v.id}")
                }
                item { RelatedRows(vm, s.v, s.v.id) }
                item { Text(t(R.string.versions), style = MaterialTheme.typography.titleMedium) }
                items(versions) { v ->
                    ListItem(
                        headlineContent = {
                            Text(
                                vm.sources.firstOrNull { it.key == v.source }?.name
                                    ?: t(R.string.source)
                            )
                        },
                        supportingContent = {
                            Text(
                                "${t.stamp(v.updated,true)} · ${t.plural(R.plurals.messages,v.count)}"
                            )
                        },
                        leadingContent = { RadioButton(v.key == s.v.key, null) },
                        modifier =
                            Modifier.clickable {
                                vm.open(v)
                                info = false
                            },
                    )
                }
            }
        }
}

@Composable
private fun Message(
    vm: ArchiveModel,
    s: Session,
    n: Entry,
    expanded: Boolean,
    roundFold: Boolean,
    turnLength: Long,
    q: String,
    toggle: () -> Unit,
    round: () -> Unit,
    meta: () -> Unit,
) {
    val t = LocalWords.current
    val user = n.role == "user" && !n.auxiliary
    var actions by remember { mutableStateOf(false) }
    Column(
        Modifier.widthIn(max = 880.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(if (user) 22.dp else 6.dp))
            .background(
                if (user) MaterialTheme.colorScheme.surfaceContainer
                else MaterialTheme.colorScheme.surface
            )
            .padding(horizontal = if (user) 12.dp else 4.dp, vertical = if (user) 8.dp else 0.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val icon =
                when {
                    user -> R.drawable.sym_account_circle
                    n.auxiliary -> R.drawable.sym_terminal
                    else -> R.drawable.sym_auto_awesome
                }
            FilledTonalIconButton(
                onClick = meta,
                modifier = Modifier.size(44.dp),
                shape = if (user) CircleShape else RoundedCornerShape(14.dp),
            ) {
                Sym(icon, t(R.string.avatar, t.role(n)), 22)
            }
            Column(Modifier.weight(1f).clickable(onClick = toggle).padding(start = 10.dp)) {
                Text(
                    t.role(n),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
                Tag(
                    if (roundFold)
                        t(R.string.collapsed) + " · " + t.plural(R.plurals.characters, turnLength)
                    else t.plural(R.plurals.characters, n.chars)
                )
            }
            Action(
                if (expanded) R.drawable.sym_unfold_less else R.drawable.sym_unfold_more,
                if (expanded) t(R.string.fold) else t(R.string.expand),
                toggle,
            )
            Box {
                Action(R.drawable.sym_more_vert, t(R.string.message_actions)) { actions = true }
                DropdownMenu(actions, { actions = false }) {
                    DropdownMenuItem(
                        { Text(t(R.string.copy_message)) },
                        {
                            actions = false
                            vm.copyBody(s.v, n)
                        },
                    )
                    if (user)
                        DropdownMenuItem(
                            {
                                Text(
                                    if (roundFold) t(R.string.open_round)
                                    else t(R.string.fold_round)
                                )
                            },
                            {
                                actions = false
                                round()
                            },
                        )
                    DropdownMenuItem(
                        { Text(t(R.string.message_data)) },
                        {
                            actions = false
                            meta()
                        },
                    )
                }
            }
        }
        if (!expanded)
            Text(
                highlight(preview(n.preview, t).ifBlank { t(R.string.empty) }, q),
                Modifier.clickable { if (roundFold) round() else toggle() }
                    .padding(vertical = 6.dp, horizontal = 4.dp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        else {
            var page by
                rememberSaveable(n.id, s.hit, s.page) {
                    mutableIntStateOf(if (s.hit == n.id) s.page else 0)
                }
            val paged = n.chars > 15000
            val data by
                produceState<Pair<Int, String>?>(null, s.v.key, n.id, page, s.hit) {
                    value = null
                    value =
                        withContext(Dispatchers.IO) {
                            val pages = vm.store.pages(s.v.key, n.id)
                            if (paged) {
                                val at = page.coerceIn(0, (pages - 1).coerceAtLeast(0))
                                var body = vm.store.bodyPage(s.v.key, n.id, at)
                                if (
                                    s.hit == n.id &&
                                        at == s.page &&
                                        at > 0 &&
                                        q.isNotEmpty() &&
                                        !body.contains(q, true)
                                ) {
                                    body =
                                        vm.store.bodyPage(s.v.key, n.id, at - 1).takeLast(256) +
                                            body
                                }
                                pages to body
                            } else
                                1 to
                                    java.io
                                        .StringWriter()
                                        .also { vm.store.writeBody(s.v.key, n.id, it) }
                                        .toString()
                        }
                }
            if (data == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else {
                val (count, txt) = data!!
                if (count > 1)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = page > 0, onClick = { page-- }) {
                            Text(t(R.string.prev_part))
                        }
                        Tag(t.num(page + 1) + " / " + t.num(count))
                        TextButton(enabled = page + 1 < count, onClick = { page++ }) {
                            Text(t(R.string.next_part))
                        }
                    }
                Box(Modifier.padding(horizontal = 4.dp, vertical = 6.dp)) {
                    DisplayBody(vm, s, n, txt, page, count, q)
                }
            }
        }
    }
}
