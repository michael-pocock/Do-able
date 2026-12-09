package com.michaelp.doable.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.michaelp.doable.ui.dragToReorder
import com.michaelp.doable.ui.rememberDragReorderState
import com.michaelp.doable.DoableApp
import com.michaelp.doable.data.GroupEntity
import com.michaelp.doable.data.ListRow
import com.michaelp.doable.data.MetaEntity
import com.michaelp.doable.data.Repository
import androidx.compose.material.icons.filled.Person
import com.michaelp.doable.data.SmartCounts
import com.michaelp.doable.sync.SyncEngine
import com.michaelp.doable.ui.tasks.ListKind
import com.michaelp.doable.ui.theme.DoableColors
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.delay
import com.michaelp.doable.update.UpdateBanner

/** Top-level entries of the list drawer: a list, or a group with its lists. */
sealed interface HomeEntry {
    val position: String?
    data class ListEntry(val list: ListRow) : HomeEntry { override val position get() = list.position }
    data class GroupEntry(val group: GroupEntity, val lists: List<ListRow>) : HomeEntry {
        override val position get() = group.position
    }
}

/** Groups and lists in the order the person chose; lists without a position keep their created order. */
fun homeEntries(lists: List<ListRow>, groups: List<GroupEntity>): List<HomeEntry> {
    val groupIds = groups.map { it.id }.toSet()
    val own = lists.filter { it.inboxOf == null }
    val loose = own.filter { it.groupId == null || it.groupId !in groupIds }.map { HomeEntry.ListEntry(it) }
    val grouped = groups.map { g -> HomeEntry.GroupEntry(g, own.filter { it.groupId == g.id }) }
    // Stable sort: entries without a position go last, in the order they came.
    return (loose + grouped).sortedWith(compareBy<HomeEntry> { it.position == null }.thenBy { it.position ?: "" })
}

private const val META_COLLAPSED = "collapsed_groups"

@Composable
fun HomeScreen(app: DoableApp, openList: (ListKind, String?) -> Unit, openSettings: () -> Unit = {}) {
    val repo = app.container.repo
    val scope = rememberCoroutineScope()
    val lists by remember { repo.lists() }.collectAsState(initial = emptyList())
    val groups by remember { repo.groups() }.collectAsState(initial = emptyList())
    val counts by remember { repo.smartCounts() }.collectAsState(initial = SmartCounts(0, 0, 0))
    val me by remember { repo.dao.observeMeta(Repository.META_USER_ID) }.collectAsState(initial = null)
    val assignedCount by remember(me) { me?.let { repo.dao.observeAssignedCount(it) } ?: flowOf(0) }.collectAsState(initial = 0)
    val sync by app.container.sync.state.collectAsState()
    val pending by remember { repo.dao.observeOutboxSize() }.collectAsState(initial = 0)
    val userName by remember { repo.dao.observeMeta(Repository.META_USER_NAME) }.collectAsState(initial = null)
    val collapsedText by remember { repo.dao.observeMeta(META_COLLAPSED) }.collectAsState(initial = null)
    val collapsed = collapsedText?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

    var newList by rememberSaveable { mutableStateOf(false) }
    var newGroup by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var groupAction by remember { mutableStateOf<Pair<GroupAction, GroupEntity>?>(null) }

    val inbox = lists.firstOrNull { it.inboxOf != null }
    val entries = homeEntries(lists, groups)
    val savedRows = homeRows(entries, collapsed)

    // While a row is held, Home shows the order being dragged; it is saved on drop.
    val listState = rememberLazyListState()
    val drag = rememberDragReorderState(listState)
    var dragRows by remember { mutableStateOf<List<HomeRow>?>(null) }
    var dragStart by remember { mutableStateOf<List<String>>(emptyList()) }
    val outdentPx = with(LocalDensity.current) { 48.dp.toPx() }
    LaunchedEffect(savedRows) { if (drag.draggingKey == null) dragRows = null }
    val rows = dragRows ?: savedRows

    drag.canTarget = { dragged, target ->
        val current = dragRows.orEmpty()
        current.any { it.key == target } && current.any { it.key == dragged }
    }
    // A list held over a group's header goes into that group (at its end) when let go.
    drag.canDropInto = { dragged, target ->
        (dragged as String).startsWith("l-") && (target as String).startsWith("g-") && dragRows.orEmpty().any { it.key == target }
    }
    drag.onDropInto = { key, target ->
        val listId = (key as String).removePrefix("l-")
        val groupId = (target as String).removePrefix("g-")
        dragRows = null
        val open = collapsed - groupId // show where it went
        app.launchIo {
            if (open != collapsed) repo.dao.setMeta(MetaEntity(META_COLLAPSED, open.joinToString(",")))
            repo.setListGroup(listId, groupId)
        }
    }
    drag.onStart = { key ->
        val groupDrag = (key as String).startsWith("g-")
        val start = homeRows(entries, collapsed, allClosed = groupDrag)
        dragRows = start
        dragStart = start.map { it.key }
    }
    drag.onMove = { from, to ->
        dragRows = dragRows?.let { current ->
            val i = current.indexOfFirst { it.key == from }
            val j = current.indexOfFirst { it.key == to }
            if (i < 0 || j < 0) current else current.toMutableList().apply { add(j, removeAt(i)) }
        }
    }
    drag.onDrop = { key, dx ->
        val current = dragRows.orEmpty()
        val index = current.indexOfFirst { it.key == key }
        val moved = (current.getOrNull(index) as? HomeRow.Item)?.list
        val target = if (moved != null) groupForSlot(current, index, outdent = dx < -outdentPx, from = moved.groupId) else null
        if (current.map { it.key } == dragStart && (moved == null || target == moved.groupId)) {
            dragRows = null // dropped where it was
        } else {
            val layout = homeLayout(current, moved?.id, target)
            app.launchIo { repo.applyHomeLayout(layout.top, layout.groups, layout.moves) }
        }
    }
    // Normally the saved order replaces the dragged one as soon as it is stored; never wait long.
    LaunchedEffect(dragRows, drag.draggingKey) {
        if (dragRows != null && drag.draggingKey == null) {
            delay(4000)
            dragRows = null
        }
    }

    fun toggleCollapsed(id: String) {
        val next = if (id in collapsed) collapsed - id else collapsed + id
        app.launchIo { repo.dao.setMeta(MetaEntity(META_COLLAPSED, next.joinToString(","))) }
    }

    Scaffold(
        bottomBar = {
            // Always at the bottom, as in To Do.
            Surface(tonalElevation = 2.dp) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.weight(1f).heightIn(min = 56.dp).clickable { newList = true }.padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Add, null, tint = DoableColors.Accent)
                        Spacer(Modifier.width(14.dp))
                        Text("New list", color = DoableColors.Accent, style = MaterialTheme.typography.bodyLarge)
                    }
                    IconButton(onClick = { newGroup = true }) {
                        Icon(Icons.Filled.CreateNewFolder, "New group", tint = DoableColors.Accent)
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), state = listState) {
            item(key = "update") { UpdateBanner(app) }
            item(key = "profile") {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(40.dp).background(DoableColors.Accent, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(userName?.take(1)?.uppercase() ?: "", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Text(userName?.takeIf { it.isNotBlank() } ?: "Do-able", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(syncLabel(sync, pending), style = MaterialTheme.typography.bodySmall, color = DoableColors.Muted)
                    }
                    IconButton(onClick = { openList(ListKind.SEARCH, null) }) { Icon(Icons.Filled.Search, "Search") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Settings") }, onClick = { menu = false; openSettings() })
                            DropdownMenuItem(text = { Text("Sign out") }, onClick = { menu = false; confirmSignOut = true })
                        }
                    }
                }
            }
            item(key = "my-day") { SmartRow(Icons.Filled.WbSunny, DoableColors.MyDayIcon, "My Day", counts.myDay) { openList(ListKind.MY_DAY, null) } }
            item(key = "important") { SmartRow(Icons.Outlined.StarOutline, DoableColors.Star, "Important", counts.important) { openList(ListKind.IMPORTANT, null) } }
            if (assignedCount > 0) {
                item(key = "assigned") {
                    SmartRow(Icons.Filled.Person, DoableColors.Accent, "Assigned to me", assignedCount) { openList(ListKind.ASSIGNED, null) }
                }
            }
            item(key = "planned") { SmartRow(Icons.Filled.CalendarMonth, DoableColors.Accent, "Planned", counts.planned) { openList(ListKind.PLANNED, null) } }
            if (inbox != null) {
                item(key = "inbox") { SmartRow(Icons.Filled.Home, DoableColors.Muted, inbox.name, inbox.openCount) { openList(ListKind.LIST, inbox.id) } }
            }
            item(key = "divider") { HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
            rows.forEachIndexed { index, row ->
                item(key = row.key) {
                    when (row) {
                        is HomeRow.Item -> {
                            // While dragged, the row shows the group it would join.
                            val dragging = drag.draggingKey == row.key
                            val indent = if (dragging) {
                                drag.intoKey != null ||
                                    groupForSlot(rows, index, outdent = drag.offsetX < -outdentPx, from = row.list.groupId) != null
                            } else {
                                row.groupId != null
                            }
                            ListRowItem(
                                row.list,
                                indent = indent,
                                dragging = dragging,
                                modifier = Modifier.dragToReorder(drag, row.key),
                                onOpen = { openList(ListKind.LIST, row.list.id) },
                            )
                        }
                        is HomeRow.Header -> GroupHeader(
                            row,
                            dragging = drag.draggingKey == row.key,
                            dropTarget = drag.intoKey == row.key,
                            modifier = Modifier.dragToReorder(drag, row.key),
                            onToggle = { toggleCollapsed(row.group.id) },
                        ) { action -> groupAction = action to row.group }
                    }
                }
            }
            if (rows.isNotEmpty()) {
                item(key = "hint") {
                    Text(
                        "Hold a list or group and drag to move it. Drop a list on a group's name to add it to that group.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DoableColors.Muted,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    )
                }
            }
        }
    }

    if (newList) {
        ListDialog(
            title = "New list",
            confirmLabel = "Create list",
            showKind = true,
            onDismiss = { newList = false },
            onConfirm = { name, icon, color, kind ->
                newList = false
                scope.launch { openList(ListKind.LIST, app.io { repo.createList(name, icon, color, kind) }) }
            },
        )
    }
    if (newGroup) {
        NameDialog("New group", "", onDismiss = { newGroup = false }) { name ->
            newGroup = false
            app.launchIo { repo.createGroup(name) }
        }
    }

    groupAction?.let { (action, group) ->
        val close = { groupAction = null }
        when (action) {
            GroupAction.Rename -> NameDialog("Rename group", group.name, onDismiss = close) { name ->
                close()
                app.launchIo { repo.renameGroup(group.id, name) }
            }
            GroupAction.Ungroup -> AlertDialog(
                onDismissRequest = close,
                title = { Text("Ungroup “${group.name}”?") },
                text = { Text("The group is removed. Its lists stay, outside any group.") },
                confirmButton = { TextButton(onClick = { close(); app.launchIo { repo.deleteGroup(group.id) } }) { Text("Ungroup") } },
                dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
            )
        }
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out?") },
            text = { Text(if (pending > 0) "$pending changes have not reached Home Assistant yet and will be lost." else "Your lists stay on Home Assistant.") },
            confirmButton = { TextButton(onClick = { confirmSignOut = false; app.launchIo { app.container.signOut(app) } }) { Text("Sign out") } },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } },
        )
    }
}

enum class GroupAction { Rename, Ungroup }

private fun syncLabel(state: SyncEngine.State, pending: Int) = when (state) {
    SyncEngine.State.Synced -> if (pending > 0) "Syncing $pending changes" else "Synced with Home Assistant"
    SyncEngine.State.Syncing -> "Syncing"
    SyncEngine.State.Offline -> if (pending > 0) "Offline, $pending changes waiting" else "Offline"
    SyncEngine.State.SignInNeeded -> "Sign in again to sync"
}

/** Every count on Home ends at the same right edge. */
private val COUNT_END = 20.dp

@Composable
private fun SmartRow(icon: ImageVector, tint: Color, label: String, count: Int, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(start = 20.dp, end = COUNT_END),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, null, tint = tint)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Count(count)
    }
}

@Composable
private fun Count(count: Int) {
    if (count > 0) Text("$count", color = DoableColors.Muted, style = MaterialTheme.typography.bodyMedium)
}

/** A list's icon: its emoji, or the default list symbol in the list's colour. */
@Composable
fun ListIcon(icon: String?, shared: Boolean, color: String? = null) {
    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
        if (!icon.isNullOrBlank()) {
            Text(icon, style = MaterialTheme.typography.titleLarge)
        } else {
            Icon(
                Icons.AutoMirrored.Filled.List,
                null,
                tint = listColor(color) ?: if (shared) DoableColors.Shared else DoableColors.Accent,
            )
        }
    }
}

@Composable
private fun ListRowItem(list: ListRow, indent: Boolean, dragging: Boolean, modifier: Modifier, onOpen: () -> Unit) {
    val shared = list.memberCount > 1
    Row(
        modifier
            .fillMaxWidth()
            .background(if (dragging) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
            .heightIn(min = 52.dp)
            .clickable(onClick = onOpen)
            .padding(start = if (indent) 44.dp else 20.dp, end = COUNT_END),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ListIcon(list.icon, shared, list.color)
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(list.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f, fill = false))
            if (shared) {
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Filled.Group, "Shared", tint = DoableColors.Muted, modifier = Modifier.size(18.dp))
            }
        }
        Count(list.openCount)
    }
}

@Composable
private fun GroupHeader(
    row: HomeRow.Header,
    dragging: Boolean,
    dropTarget: Boolean,
    modifier: Modifier,
    onToggle: () -> Unit,
    onAction: (GroupAction) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val background = when {
        dropTarget -> DoableColors.Accent.copy(alpha = 0.18f)
        dragging -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> Color.Transparent
    }
    Box(
        modifier
            .background(background)
            .then(if (dropTarget) Modifier.border(2.dp, DoableColors.Accent, RoundedCornerShape(10.dp)) else Modifier),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .clickable(onClick = onToggle)
                .padding(start = 20.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(row.group.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (dropTarget) {
                Text(
                    "Drop to add",
                    color = DoableColors.Accent,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
            if (!row.open) Count(row.openCount)
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Group options") }
            Icon(if (row.open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, if (row.open) "Collapse" else "Expand", modifier = Modifier.padding(end = 12.dp))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Rename group") }, onClick = { menu = false; onAction(GroupAction.Rename) })
            DropdownMenuItem(text = { Text("Ungroup lists") }, onClick = { menu = false; onAction(GroupAction.Ungroup) })
        }
    }
}

@Composable
fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onConfirm(name.trim()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
