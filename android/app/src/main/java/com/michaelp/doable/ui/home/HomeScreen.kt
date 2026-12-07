package com.michaelp.doable.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.unit.dp
import com.michaelp.doable.DoableApp
import com.michaelp.doable.data.GroupEntity
import com.michaelp.doable.data.ListRow
import com.michaelp.doable.data.MetaEntity
import com.michaelp.doable.data.Repository
import com.michaelp.doable.data.SmartCounts
import com.michaelp.doable.sync.SyncEngine
import com.michaelp.doable.ui.tasks.ListKind
import com.michaelp.doable.ui.theme.DoableColors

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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(app: DoableApp, openList: (ListKind, String?) -> Unit, openReorder: () -> Unit = {}) {
    val repo = app.container.repo
    val lists by remember { repo.lists() }.collectAsState(initial = emptyList())
    val groups by remember { repo.groups() }.collectAsState(initial = emptyList())
    val counts by remember { repo.smartCounts() }.collectAsState(initial = SmartCounts(0, 0, 0))
    val sync by app.container.sync.state.collectAsState()
    val pending by remember { repo.dao.observeOutboxSize() }.collectAsState(initial = 0)
    val userName by remember { repo.dao.observeMeta(Repository.META_USER_NAME) }.collectAsState(initial = null)
    val myId by remember { repo.dao.observeMeta(Repository.META_USER_ID) }.collectAsState(initial = null)
    val collapsedText by remember { repo.dao.observeMeta(META_COLLAPSED) }.collectAsState(initial = null)
    val collapsed = collapsedText?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

    var newList by rememberSaveable { mutableStateOf(false) }
    var newGroup by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var listAction by remember { mutableStateOf<Pair<ListAction, ListRow>?>(null) }
    var groupAction by remember { mutableStateOf<Pair<GroupAction, GroupEntity>?>(null) }

    val inbox = lists.firstOrNull { it.inboxOf != null }
    val entries = homeEntries(lists, groups)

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
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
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
                            DropdownMenuItem(text = { Text("Reorder lists") }, onClick = { menu = false; openReorder() })
                            DropdownMenuItem(text = { Text("Sign out") }, onClick = { menu = false; confirmSignOut = true })
                        }
                    }
                }
            }
            item { SmartRow(Icons.Filled.WbSunny, DoableColors.MyDayIcon, "My Day", counts.myDay) { openList(ListKind.MY_DAY, null) } }
            item { SmartRow(Icons.Outlined.StarOutline, DoableColors.Star, "Important", counts.important) { openList(ListKind.IMPORTANT, null) } }
            item { SmartRow(Icons.Filled.CalendarMonth, DoableColors.Accent, "Planned", counts.planned) { openList(ListKind.PLANNED, null) } }
            if (inbox != null) {
                item { SmartRow(Icons.Filled.Home, DoableColors.Muted, inbox.name, inbox.openCount) { openList(ListKind.LIST, inbox.id) } }
            }
            item { HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
            entries.forEach { entry ->
                when (entry) {
                    is HomeEntry.ListEntry -> item(key = entry.list.id) {
                        ListRowItem(entry.list, indent = false, myId = myId, onOpen = { openList(ListKind.LIST, entry.list.id) }) { action ->
                            if (action == ListAction.Reorder) openReorder() else listAction = action to entry.list
                        }
                    }
                    is HomeEntry.GroupEntry -> {
                        val open = entry.group.id !in collapsed
                        item(key = "g-" + entry.group.id) {
                            GroupHeader(entry.group, open, onToggle = { toggleCollapsed(entry.group.id) }) { action ->
                                if (action == GroupAction.Reorder) openReorder() else groupAction = action to entry.group
                            }
                        }
                        if (open) {
                            items(entry.lists, key = { it.id }) { list ->
                                ListRowItem(list, indent = true, myId = myId, onOpen = { openList(ListKind.LIST, list.id) }) { action ->
                                    if (action == ListAction.Reorder) openReorder() else listAction = action to list
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (newList) {
        NameDialog(
            title = "New list",
            initial = "",
            onDismiss = { newList = false },
            onConfirm = { name ->
                newList = false
                app.launchIo {
                    val id = repo.createList(name)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { openList(ListKind.LIST, id) }
                }
            },
        )
    }
    if (newGroup) {
        NameDialog("New group", "", onDismiss = { newGroup = false }) { name ->
            newGroup = false
            app.launchIo { repo.createGroup(name) }
        }
    }

    listAction?.let { (action, list) ->
        val close = { listAction = null }
        when (action) {
            ListAction.Rename -> NameDialog("Rename list", list.name, onDismiss = close) { name ->
                close()
                app.launchIo { repo.renameList(list.id, name) }
            }
            ListAction.Icon -> IconDialog(list.icon, onDismiss = close) { icon ->
                close()
                app.launchIo { repo.setListIcon(list.id, icon) }
            }
            ListAction.Group -> GroupPickerDialog(groups, list.groupId, onDismiss = close, onNewGroup = { name ->
                close()
                app.launchIo { repo.setListGroup(list.id, repo.createGroup(name)) }
            }) { groupId ->
                close()
                app.launchIo { repo.setListGroup(list.id, groupId) }
            }
            ListAction.Reorder -> Unit
            ListAction.Delete -> AlertDialog(
                onDismissRequest = close,
                title = { Text("Delete “${list.name}”?") },
                text = { Text(if (list.memberCount > 1) "Everyone it is shared with loses it too." else "Its tasks are deleted with it.") },
                confirmButton = { TextButton(onClick = { close(); app.launchIo { repo.deleteList(list.id) } }) { Text("Delete") } },
                dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
            )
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
            GroupAction.Reorder -> Unit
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

enum class ListAction { Rename, Icon, Group, Reorder, Delete }
enum class GroupAction { Rename, Reorder, Ungroup }

private fun syncLabel(state: SyncEngine.State, pending: Int) = when (state) {
    SyncEngine.State.Synced -> if (pending > 0) "Syncing $pending changes" else "Synced with Home Assistant"
    SyncEngine.State.Syncing -> "Syncing"
    SyncEngine.State.Offline -> if (pending > 0) "Offline, $pending changes waiting" else "Offline"
    SyncEngine.State.SignInNeeded -> "Sign in again to sync"
}

@Composable
private fun SmartRow(icon: ImageVector, tint: Color, label: String, count: Int, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, null, tint = tint)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (count > 0) Text("$count", color = DoableColors.Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A list's icon: its emoji, or the default list symbol. */
@Composable
fun ListIcon(icon: String?, shared: Boolean) {
    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
        if (!icon.isNullOrBlank()) {
            Text(icon, style = MaterialTheme.typography.titleLarge)
        } else {
            Icon(Icons.AutoMirrored.Filled.List, null, tint = if (shared) DoableColors.Shared else DoableColors.Accent)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ListRowItem(list: ListRow, indent: Boolean, myId: String?, onOpen: () -> Unit, onAction: (ListAction) -> Unit) {
    val shared = list.memberCount > 1
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .combinedClickable(onClick = onOpen, onLongClick = { menu = true }, onLongClickLabel = "List options")
                .padding(start = if (indent) 44.dp else 20.dp, end = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ListIcon(list.icon, shared)
            Text(list.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f, fill = false))
            if (shared) Icon(Icons.Filled.Group, "Shared", tint = DoableColors.Muted, modifier = Modifier.size(18.dp))
            Spacer(Modifier.weight(1f))
            if (list.openCount > 0) Text("${list.openCount}", color = DoableColors.Muted, style = MaterialTheme.typography.bodyMedium)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Rename list") }, onClick = { menu = false; onAction(ListAction.Rename) })
            DropdownMenuItem(text = { Text("Change icon") }, onClick = { menu = false; onAction(ListAction.Icon) })
            DropdownMenuItem(text = { Text(if (list.groupId == null) "Add to group" else "Move to group") }, onClick = { menu = false; onAction(ListAction.Group) })
            DropdownMenuItem(text = { Text("Reorder lists") }, onClick = { menu = false; onAction(ListAction.Reorder) })
            if (list.ownerId == myId) {
                DropdownMenuItem(
                    text = { Text("Delete list", color = MaterialTheme.colorScheme.error) },
                    onClick = { menu = false; onAction(ListAction.Delete) },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupHeader(group: GroupEntity, open: Boolean, onToggle: () -> Unit, onAction: (GroupAction) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .combinedClickable(onClick = onToggle, onLongClick = { menu = true }, onLongClickLabel = "Group options")
                .padding(start = 20.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(group.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Group options") }
            Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, if (open) "Collapse" else "Expand", modifier = Modifier.padding(end = 12.dp))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Rename group") }, onClick = { menu = false; onAction(GroupAction.Rename) })
            DropdownMenuItem(text = { Text("Reorder lists") }, onClick = { menu = false; onAction(GroupAction.Reorder) })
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

@Composable
private fun GroupPickerDialog(
    groups: List<GroupEntity>,
    current: String?,
    onDismiss: () -> Unit,
    onNewGroup: (String) -> Unit,
    onPick: (String?) -> Unit,
) {
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        NameDialog("New group", "", onDismiss = onDismiss, onConfirm = onNewGroup)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move to group") },
        text = {
            Column {
                groups.forEach { g ->
                    Text(
                        g.name,
                        fontWeight = if (g.id == current) FontWeight.Bold else null,
                        modifier = Modifier.fillMaxWidth().clickable { onPick(g.id) }.padding(vertical = 12.dp),
                    )
                }
                if (current != null) {
                    Text("No group", modifier = Modifier.fillMaxWidth().clickable { onPick(null) }.padding(vertical = 12.dp))
                }
                Text(
                    "New group…",
                    color = DoableColors.Accent,
                    modifier = Modifier.fillMaxWidth().clickable { naming = true }.padding(vertical = 12.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
