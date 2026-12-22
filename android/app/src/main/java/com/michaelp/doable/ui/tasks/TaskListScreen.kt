package com.michaelp.doable.ui.tasks

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.BorderStroke
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Delete
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.michaelp.doable.data.ShoppingEntry
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.michaelp.doable.DoableApp
import com.michaelp.doable.data.ListKinds
import com.michaelp.doable.data.TaskRow
import com.michaelp.doable.ui.Format
import com.michaelp.doable.ui.dragToReorder
import com.michaelp.doable.ui.home.ListDialog
import com.michaelp.doable.ui.home.listColor
import com.michaelp.doable.ui.rememberDragReorderState
import kotlinx.coroutines.launch
import com.michaelp.doable.ui.theme.DoableColors
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.delay

enum class ListKind { MY_DAY, IMPORTANT, PLANNED, ASSIGNED, LIST, SEARCH }

/** HA people by id, for "Assigned to" on task rows. */
private val LocalPeople = compositionLocalOf<Map<String, String>> { emptyMap() }

/** Which way a swipe ticks a task off (the other way deletes); OFF while a task is being dragged. */
private val LocalSwipe = compositionLocalOf { SwipeComplete.DEFAULT }

/** Deletes a task swiped away, with Undo. */
private val LocalSwipeDelete = compositionLocalOf<(String) -> Unit> { {} }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskListScreen(
    app: DoableApp,
    kind: ListKind,
    listId: String?,
    back: () -> Unit,
    openTask: (String) -> Unit,
    openShare: (String) -> Unit = {},
    openBin: (String) -> Unit = {},
    openList: (String) -> Unit = {},
) {
    val vm = viewModel(key = "tasks-$kind-$listId") { TaskListViewModel(app, kind, listId, createSavedStateHandle()) }
    val today by vm.today.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val list by vm.list.collectAsStateWithLifecycle()
    val pref by vm.pref.collectAsStateWithLifecycle()
    val members by vm.lists.collectAsStateWithLifecycle()
    val shared = members.firstOrNull { it.id == listId }?.let { it.memberCount > 1 } == true
    val myId by vm.myId.collectAsStateWithLifecycle()
    val peopleNames by vm.people.collectAsStateWithLifecycle()
    val allTasks by vm.tasks.collectAsStateWithLifecycle()
    val swipe by vm.swipe.collectAsStateWithLifecycle()
    val sort = if (kind == ListKind.LIST) pref?.sort else null
    // Search inside this list: the bar's search button filters what is shown, in place.
    var finding by rememberSaveable(kind, listId) { mutableStateOf(false) }
    var find by rememberSaveable(kind, listId) { mutableStateOf("") }
    val tasks = sortTasks(allTasks, sort).let { all -> if (finding) all.filter { matchesFind(it, find) } else all }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val title = when (kind) {
        ListKind.MY_DAY -> "My Day"
        ListKind.IMPORTANT -> "Important"
        ListKind.ASSIGNED -> "Assigned to me"
        ListKind.PLANNED -> "Planned"
        ListKind.LIST -> list?.name ?: ""
        ListKind.SEARCH -> "Search"
    }
    val listTint = if (kind == ListKind.LIST) listColor(list?.color) else null
    val onTint = if (listTint != null) Color.White else MaterialTheme.colorScheme.onSurface
    val tint = when {
        listTint != null -> listTint
        kind == ListKind.MY_DAY -> DoableColors.MyDayTint
        shared -> DoableColors.SharedTint
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }
    val showList = kind != ListKind.LIST
    var completedOpen by rememberSaveable { mutableStateOf(true) }
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var pickSort by remember { mutableStateOf(false) }
    val isInbox = list?.inboxOf != null
    val shopping = kind == ListKind.LIST && list?.kind == ListKinds.SHOPPING
    val isOwner = list?.ownerId == myId
    val snackbar = remember { SnackbarHostState() }
    // Pull down from the top: catch up now, and sync this list with To Do if it is synced there.
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }
    val listState = rememberLazyListState()
    val drag = rememberDragReorderState(listState)
    var dragOrder by remember { mutableStateOf<List<String>?>(null) }
    // Starred tasks stay on top: a task moves only among the ones starred the same as it.
    val starred = allTasks.filter { it.important }.map { it.id }.toSet()
    drag.canTarget = { dragged, target -> dragOrder?.contains(target) == true && ((dragged in starred) == (target in starred)) }
    drag.onStart = { dragOrder = tasks.filter { !it.done }.map { it.id } }
    drag.onMove = { from, to ->
        dragOrder = dragOrder?.toMutableList()?.apply {
            val i = indexOf(from)
            val j = indexOf(to)
            if (i >= 0 && j >= 0) add(j, removeAt(i))
        }
    }
    drag.onDrop = { key, _ ->
        val order = dragOrder.orEmpty()
        val byId = tasks.associateBy { it.id }
        if (order == tasks.filter { !it.done }.map { it.id }) {
            dragOrder = null
        } else {
            // Only the dragged task's own part (starred or not) is in position order.
            val part = byId[key]?.important
            vm.moveTaskTo(order.mapNotNull { id -> byId[id]?.takeIf { it.important == part }?.let { id to it.position } }, key as String)
        }
    }
    // Whether this list syncs with Microsoft To Do (known only when linked and connected).
    val msList by vm.msList.collectAsStateWithLifecycle()
    var confirmStopSync by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }

    // Selection: hold a task (without dragging it) to start, then tap tasks to add or remove them.
    var selected by rememberSaveable { mutableStateOf(setOf<String>()) }
    val selectedTasks = tasks.filter { it.id in selected }
    val selecting = selectedTasks.isNotEmpty()
    var pickTarget by remember { mutableStateOf<String?>(null) }
    fun toggle(id: String) { selected = if (id in selected) selected - id else selected + id }
    drag.onHold = { key -> dragOrder = null; toggle(key as String) }
    BackHandler(enabled = selecting) { selected = emptySet() }
    BackHandler(enabled = finding && !selecting) { finding = false; find = "" }

    LaunchedEffect(dragOrder, drag.draggingKey) {
        if (dragOrder != null && drag.draggingKey == null) {
            delay(1500)
            dragOrder = null
        }
    }

    // Changes the server kept instead of ours.
    val notice by vm.notice.collectAsStateWithLifecycle()
    LaunchedEffect(notice?.id) {
        val n = notice ?: return@LaunchedEffect
        snackbar.showSnackbar(n.text)
        vm.dismissNotice(n.id)
    }

    fun deleteWithUndo(ids: List<String>) {
        vm.deleteTasks(ids)
        // Undo is for this delete only. A snackbar with an action otherwise stays until tapped,
        // so the next delete's waited behind it and Undo brought back an older deleted task.
        snackbar.currentSnackbarData?.dismiss()
        scope.launch {
            val text = if (ids.size == 1) "Task deleted" else "${ids.size} tasks deleted"
            if (snackbar.showSnackbar(text, actionLabel = "Undo", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                vm.restoreTasks(ids)
            }
        }
    }

    // A deleted list (by its owner, elsewhere) closes.
    LaunchedEffect(list?.deleted) { if (list?.deleted == true) back() }

    CompositionLocalProvider(
        LocalPeople provides peopleNames,
        LocalSwipeDelete provides { id -> deleteWithUndo(listOf(id)) },
        LocalSwipe provides if (drag.draggingKey == null && !selecting) swipe else SwipeComplete.OFF,
    ) {
    Scaffold(
        containerColor = tint,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            if (selecting) {
                SelectionBar(
                    count = selectedTasks.size,
                    onClose = { selected = emptySet() },
                    onSelectAll = { selected = tasks.map { it.id }.toSet() },
                    onImportant = {
                        val ids = selectedTasks.map { it.id }
                        selected = emptySet()
                        vm.markImportant(ids)
                    },
                    onMove = { pickTarget = "move" },
                    onCopy = { pickTarget = "copy" },
                    onDelete = {
                        val ids = selectedTasks.map { it.id }
                        selected = emptySet()
                        deleteWithUndo(ids)
                    },
                )
            } else TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = tint,
                    navigationIconContentColor = onTint,
                    actionIconContentColor = onTint,
                ),
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    if (finding) {
                        val focus = remember { FocusRequester() }
                        LaunchedEffect(Unit) { focus.requestFocus() }
                        TextField(
                            value = find,
                            onValueChange = { find = it },
                            placeholder = { Text("Search this list", color = onTint.copy(alpha = 0.7f)) },
                            singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedTextColor = onTint,
                                unfocusedTextColor = onTint,
                                cursorColor = onTint,
                            ),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                    } else if (kind == ListKind.SEARCH) {
                        TextField(
                            value = query,
                            onValueChange = vm::setQuery,
                            placeholder = { Text("Search titles, notes and steps") },
                            singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                },
                actions = {
                    if (finding) {
                        IconButton(onClick = { finding = false; find = "" }) { Icon(Icons.Filled.Close, "Close search") }
                    } else if (kind != ListKind.SEARCH) {
                        IconButton(onClick = { finding = true }) { Icon(Icons.Filled.Search, "Search this list") }
                    }
                    if (!finding && kind == ListKind.LIST && list != null && list?.inboxOf == null) {
                        IconButton(onClick = { openShare(listId!!) }) {
                            Icon(Icons.Filled.PersonAdd, if (shared) "Sharing" else "Share list", tint = if (shared && listTint == null) DoableColors.Shared else LocalContentColor.current)
                        }
                    }
                    if (!finding && kind == ListKind.LIST && list != null) {
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "List options") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                if (!isInbox) {
                                    MenuItem("Rename list") { menu = false; rename = true }
                                }
                                MenuItem("List settings") { menu = false; settingsOpen = true }
                                MenuItem("Sort by") { menu = false; pickSort = true }
                                MenuItem("Reorder tasks") {
                                    menu = false
                                    vm.setSort(null)
                                    scope.launch { snackbar.showSnackbar("Hold a task and drag it to move it.") }
                                }
                                MenuItem("Send a copy") {
                                    menu = false
                                    if (tasks.any { !it.done }) {
                                        sendCopy(context, title, listAsText(title, tasks))
                                    } else {
                                        scope.launch { snackbar.showSnackbar("No open tasks to send.") }
                                    }
                                }
                                if (tasks.any { it.done }) {
                                    MenuItem("Send a copy with completed") {
                                        menu = false
                                        sendCopy(context, title, listAsText(title, tasks, withCompleted = true))
                                    }
                                }
                                MenuItem("Recycle bin") { menu = false; openBin(listId!!) }
                                if (!isInbox) {
                                    MenuItem("Duplicate list") {
                                        menu = false
                                        vm.duplicateList(openList)
                                    }
                                    if (isOwner) {
                                        DropdownMenuItem(
                                            text = { Text("Delete list", color = MaterialTheme.colorScheme.error) },
                                            onClick = { menu = false; confirmDelete = true },
                                        )
                                    } else {
                                        DropdownMenuItem(
                                            text = { Text("Leave list", color = MaterialTheme.colorScheme.error) },
                                            onClick = { menu = false; confirmLeave = true },
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (kind != ListKind.SEARCH) AddTaskBar(
                tint,
                shopping = shopping,
                suggest = vm::shoppingSuggestions,
            ) { text, quantity -> vm.addTask(text, quantity, shopping) }
        },
    ) { padding ->
        val savedOpen = tasks.filter { !it.done }
        // Most recently ticked first, as in To Do.
        val done = tasks.filter { it.done }.sortedByDescending { it.completedAt }
        val open = dragOrder?.let { order -> order.mapNotNull { id -> savedOpen.firstOrNull { it.id == id } } + savedOpen.filter { it.id !in order } } ?: savedOpen
        LaunchedEffect(savedOpen.map { it.id to it.position }) { if (drag.draggingKey == null) dragOrder = null }
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = vm::refresh,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (kind != ListKind.SEARCH) {
                item {
                    Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                        Text(
                            (list?.icon?.let { "$it " } ?: "") + title,
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (listTint != null) Color.White else Color.Unspecified,
                        )
                        sortLabel(sort)?.let { label ->
                            TextButton(onClick = { vm.setSort(null) }) {
                                Text("Sorted by $label  ✕", color = onTint)
                            }
                        }
                        if (kind == ListKind.MY_DAY) {
                            Text(Format.longDate(LocalDate.parse(today)), color = DoableColors.Muted)
                        }
                    }
                }
            }
            if (finding && find.isNotBlank() && open.isEmpty() && done.isEmpty()) {
                item(key = "no-match") {
                    Text("Nothing in this list matches \"${find.trim()}\"", Modifier.padding(16.dp), color = onTint)
                }
            }
            if (kind == ListKind.PLANNED) {
                plannedGroups(open, LocalDate.parse(today)).forEach { (label, rows) ->
                    item(key = "h-$label") { SectionHeader(label) }
                    items(rows, key = { it.id }) {
                        TaskCard(vm, it, showList, openTask, selected = it.id in selected, selecting = selecting, onSelect = ::toggle)
                    }
                }
            } else {
                val canDrag = kind == ListKind.LIST && sort == null && !finding
                items(open, key = { it.id }) { task ->
                    TaskCard(
                        vm, task, showList, openTask, Modifier.dragToReorder(drag, task.id, enabled = canDrag),
                        selected = task.id in selected, selecting = selecting, onSelect = ::toggle, holdSelects = !canDrag,
                        shopping = shopping,
                    )
                }
                if (done.isNotEmpty()) {
                    item(key = "completed") {
                        Row(
                            Modifier.fillMaxWidth().clickable { completedOpen = !completedOpen }.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(if (completedOpen) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = onTint)
                            Text((if (shopping) "Purchased " else "Completed ") + done.size, fontWeight = FontWeight.SemiBold, color = onTint)
                        }
                    }
                    if (completedOpen || (finding && find.isNotBlank())) items(done, key = { it.id }) {
                        TaskCard(vm, it, showList, openTask, selected = it.id in selected, selecting = selecting, onSelect = ::toggle, shopping = shopping)
                    }
                }
            }
        }
        }
    }
    }

    if (rename && list != null) {
        ListDialog(
            title = "Rename list",
            confirmLabel = "Save",
            initialName = list!!.name,
            initialIcon = list!!.icon,
            initialColor = list!!.color,
            onDismiss = { rename = false },
        ) { name, icon, color, _ ->
            rename = false
            vm.updateList(name, icon, color)
        }
    }
    if (pickSort) {
        AlertDialog(
            onDismissRequest = { pickSort = false },
            title = { Text("Sort by") },
            text = {
                Column {
                    (if (shopping) SHOPPING_SORTS else SORTS).forEach { (key, label) ->
                        Text(
                            label,
                            fontWeight = if (key == sort) FontWeight.Bold else null,
                            modifier = Modifier.fillMaxWidth().clickable {
                                pickSort = false
                                vm.setSort(key)
                            }.padding(vertical = 12.dp),
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickSort = false }) { Text("Cancel") } },
        )
    }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Leave “${list?.name}”?") },
            text = { Text("The list and its tasks disappear from your lists. The owner can share it with you again.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    vm.leave(back)
                }) { Text("Leave") }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Cancel") } },
        )
    }
    pickTarget?.let { action ->
        val ids = selectedTasks.map { it.id }
        AlertDialog(
            onDismissRequest = { pickTarget = null },
            title = { Text(if (action == "move") "Move ${ids.size} to" else "Copy ${ids.size} to") },
            text = {
                LazyColumn {
                    items(members.filter { action == "copy" || it.id != listId }, key = { it.id }) { l ->
                        Text(
                            (l.icon?.let { "$it " } ?: "") + l.name,
                            Modifier.fillMaxWidth().clickable {
                                pickTarget = null
                                selected = emptySet()
                                vm.moveOrCopy(ids, l.id, move = action == "move")
                                scope.launch {
                                    snackbar.showSnackbar("${if (action == "move") "Moved" else "Copied"} to ${l.name}")
                                }
                            }.padding(vertical = 12.dp),
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { pickTarget = null }) { Text("Cancel") } },
        )
    }

    if (settingsOpen && list != null) {
        val l = list!!
        AlertDialog(
            onDismissRequest = { settingsOpen = false },
            title = { Text("List settings") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (l.inboxOf == null) {
                        Text("Type", fontWeight = FontWeight.SemiBold)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            listOf(ListKinds.TASKS to "Tasks", ListKinds.SHOPPING to "Shopping").forEach { (key, label) ->
                                Row(
                                    Modifier.clickable { vm.setListKind(l.id, key) }.padding(end = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected = l.kind == key, onClick = { vm.setListKind(l.id, key) })
                                    Text(label)
                                }
                            }
                        }
                    }
                    msList?.let { m ->
                        SettingSwitch(
                            "Sync with Microsoft To Do",
                            if (m.synced) "Switch off to keep this list in Do-able only." else "Switch on to keep it in step with To Do.",
                            m.synced,
                        ) { on -> if (on) vm.setListSync(true) else confirmStopSync = true }
                    }
                    SettingSwitch(
                        "Remove duplicate completed items",
                        "Keeps only the latest completed item of each name. Items still to do are never touched.",
                        l.dedupDone,
                    ) { on -> vm.setListDedup(l.id, on) }
                }
            },
            confirmButton = { TextButton(onClick = { settingsOpen = false }) { Text("Done") } },
        )
    }

    if (confirmStopSync) {
        AlertDialog(
            onDismissRequest = { confirmStopSync = false },
            title = { Text("Stop syncing with To Do?") },
            text = {
                Text(
                    "This list stays in Do-able as a list of its own, and Microsoft To Do keeps its copy. " +
                        "Nothing is deleted; changes just stop going between them.",
                )
            },
            confirmButton = { TextButton(onClick = { confirmStopSync = false; vm.setListSync(false) }) { Text("Stop syncing") } },
            dismissButton = { TextButton(onClick = { confirmStopSync = false }) { Text("Cancel") } },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete “${list?.name}”?") },
            text = { Text(if (shared) "Everyone it is shared with loses it too." else "Its tasks are deleted with it.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    vm.deleteList()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/** Sort options of a list; null (not listed) is the person's own order. */
val SORTS = listOf(
    "importance" to "Importance",
    "due" to "Due date",
    "my_day" to "Added to My Day",
    "alpha" to "Alphabetically",
    "created" to "Creation date",
)

/** Shopping lists have no due dates or My Day, but can sort by quantity. */
val SHOPPING_SORTS = listOf(
    "importance" to "Importance",
    "quantity" to "Quantity",
    "alpha" to "Alphabetically",
    "created" to "Creation date",
)

fun sortLabel(sort: String?): String? = (SORTS + SHOPPING_SORTS).firstOrNull { it.first == sort }?.second

/** Sorts tasks for display; ties keep the person's own order, in which starred tasks come first. */
fun sortTasks(tasks: List<TaskRow>, sort: String?): List<TaskRow> = when (sort) {
    "importance" -> tasks.sortedBy { !it.important }
    "due" -> tasks.sortedWith(compareBy<TaskRow> { it.due == null }.thenBy { it.due ?: "" })
    "my_day" -> tasks.sortedBy { !it.inMyDay }
    "alpha" -> tasks.sortedBy { it.title.lowercase() }
    "created" -> tasks.sortedByDescending { it.createdAt }
    // Most first: whole numbers by size, then other amounts ("16 oz") by text, then items without one.
    "quantity" -> tasks.sortedWith(
        compareBy<TaskRow> { if (it.quantity == null) 2 else if (ShoppingEntry.count(it.quantity) != null) 0 else 1 }
            .thenByDescending { ShoppingEntry.count(it.quantity) ?: 0 }
            .thenBy { it.quantity?.lowercase() ?: "" },
    )
    else -> tasks.sortedBy { !it.important }
}

/** The list as plain text, for the share sheet: open tasks only, unless [withCompleted]. */
fun listAsText(title: String, tasks: List<TaskRow>, withCompleted: Boolean = false): String = buildString {
    append(title)
    fun line(t: TaskRow) = t.title + (t.quantity?.let { " ($it)" } ?: "")
    tasks.filter { !it.done }.forEach { append("\n◯ ").append(line(it)) }
    val done = tasks.filter { it.done }
    if (withCompleted && done.isNotEmpty()) {
        append("\n\nCompleted")
        done.forEach { append("\n✓ ").append(line(it)) }
    }
}

private fun sendCopy(context: android.content.Context, title: String, text: String) {
    val send = android.content.Intent(android.content.Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(android.content.Intent.EXTRA_SUBJECT, title)
        .putExtra(android.content.Intent.EXTRA_TEXT, text)
    context.startActivity(android.content.Intent.createChooser(send, "Send a copy"))
}

private fun plannedGroups(rows: List<TaskRow>, today: LocalDate): List<Pair<String, List<TaskRow>>> {
    fun dateOf(t: TaskRow): LocalDate? = Format.parseDate(t.due) ?: Format.parseDate(t.remindAt?.take(10))
    val groups = linkedMapOf<String, MutableList<TaskRow>>()
    for (label in listOf("Overdue", "Today", "Tomorrow", "This week", "Later")) groups[label] = mutableListOf()
    for (t in rows) {
        val d = dateOf(t) ?: continue
        val days = ChronoUnit.DAYS.between(today, d)
        val label = when {
            days < 0 -> "Overdue"
            days == 0L -> "Today"
            days == 1L -> "Tomorrow"
            days < 7 -> "This week"
            else -> "Later"
        }
        groups.getValue(label).add(t)
    }
    return groups.filterValues { it.isNotEmpty() }.toList()
}

@Composable
private fun SectionHeader(label: String) {
    Text(label, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 2.dp))
}

@Composable
fun CheckCircle(done: Boolean, onToggle: () -> Unit) {
    Box(Modifier.size(44.dp).clickable(onClick = onToggle), contentAlignment = Alignment.Center) {
        if (done) {
            Box(Modifier.size(22.dp).background(DoableColors.Accent, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Check, "Mark not done", tint = Color.White, modifier = Modifier.size(16.dp))
            }
        } else {
            Box(Modifier.size(22.dp).border(2.dp, DoableColors.Muted, CircleShape))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun TaskCard(
    vm: TaskListViewModel,
    task: TaskRow,
    showList: Boolean,
    openTask: (String) -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    selecting: Boolean = false,
    onSelect: (String) -> Unit = {},
    /** False where holding the row drags it (the drag reports a hold without moving instead). */
    holdSelects: Boolean = true,
    /** A shopping item: its quantity instead of dates and steps. */
    shopping: Boolean = false,
) {
    val (fromStart, fromEnd) = LocalSwipe.current.actions(LocalLayoutDirection.current == LayoutDirection.Rtl)
    val swipeState = rememberSwipeToDismissBoxState()
    val latest by rememberUpdatedState(task)
    val actions by rememberUpdatedState(fromStart to fromEnd)
    val delete by rememberUpdatedState(LocalSwipeDelete.current)
    var gone by remember(task.id) { mutableStateOf(false) }
    // Swiped all the way, once per swipe whatever recomposes. Completing slides the row back in,
    // since it stays (in the Completed section, or back among the open ones); deleting removes it.
    OnSwiped(swipeState) { value ->
        val action = if (value == SwipeToDismissBoxValue.StartToEnd) actions.first else actions.second
        when (action) {
            SwipeAction.COMPLETE -> {
                vm.setCompleted(latest)
                swipeState.reset()
            }
            SwipeAction.DELETE -> {
                // Hide the row until the list drops it, and settle at once: the saved state
                // must not come back swiped if Undo brings the task back.
                gone = true
                swipeState.snapTo(SwipeToDismissBoxValue.Settled)
                delete(latest.id)
            }
            null -> swipeState.reset()
        }
    }
    if (gone) return
    SwipeToDismissBox(
        state = swipeState,
        modifier = modifier.fillMaxWidth(),
        enableDismissFromStartToEnd = fromStart != null,
        enableDismissFromEndToStart = fromEnd != null,
        gesturesEnabled = fromStart != null || fromEnd != null,
        backgroundContent = {
            val direction = swipeState.dismissDirection
            SwipeBackground(direction, if (direction == SwipeToDismissBoxValue.StartToEnd) fromStart else fromEnd, task.done)
        },
    ) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 1.dp,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.combinedClickable(
                onClick = { if (selecting) onSelect(task.id) else openTask(task.id) },
                onLongClick = if (holdSelects) ({ onSelect(task.id) }) else null,
            ).padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CheckCircle(task.done) { vm.setCompleted(task) }
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(
                    task.title,
                    style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (task.done) TextDecoration.LineThrough else null,
                    color = if (task.done) DoableColors.Muted else MaterialTheme.colorScheme.onSurface,
                )
                val meta = if (shopping) {
                    buildList { if (task.notes.isNotBlank()) add("Note" to null) }
                } else buildList {
                    if (showList) add(task.listName to null)
                    task.assignee?.let { id -> LocalPeople.current[id]?.let { add("👤 $it" to null) } }
                    task.quantity?.let { add(it to null) }
                    if (task.inMyDay && !showList) add("My Day" to null)
                    Format.due(task.due)?.let { add(it to if (Format.isOverdue(task.due) && !task.done) DoableColors.Overdue else null) }
                    if (task.stepsTotal > 0) add("${task.stepsDone} of ${task.stepsTotal}" to null)
                    Format.reminder(task.remindAt)?.let { add(it to null) }
                    Format.repeat(task.recurrence)?.let { add(it to null) }
                    if (task.notes.isNotBlank()) add("Note" to null)
                }
                if (meta.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        meta.forEach { (text, color) ->
                            Text(text, style = MaterialTheme.typography.bodySmall, color = color ?: DoableColors.Muted)
                        }
                    }
                }
            }
            if (shopping) QuantityTag(vm, task)
            IconButton(onClick = { vm.toggleImportant(task) }) {
                if (task.important) Icon(Icons.Filled.Star, "Remove importance", tint = DoableColors.Star)
                else Icon(Icons.Outlined.StarOutline, "Mark as important", tint = DoableColors.Muted)
            }
        }
    }
    }
}

/**
 * Behind a task being swiped, on the side it is uncovering: a tick (or undo, for a done task)
 * on the accent colour, or a bin on red.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeBackground(direction: SwipeToDismissBoxValue, action: SwipeAction?, done: Boolean) {
    if (direction == SwipeToDismissBoxValue.Settled || action == null) return
    val color = if (action == SwipeAction.DELETE) MaterialTheme.colorScheme.error else DoableColors.Accent
    Box(
        Modifier.fillMaxSize().background(color, RoundedCornerShape(12.dp)).padding(horizontal = 20.dp),
        contentAlignment = if (direction == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd,
    ) {
        when {
            action == SwipeAction.DELETE -> Icon(Icons.Filled.Delete, "Delete", tint = MaterialTheme.colorScheme.onError)
            done -> Icon(Icons.AutoMirrored.Filled.Undo, "Mark not done", tint = Color.White)
            else -> Icon(Icons.Filled.Check, "Mark done", tint = Color.White)
        }
    }
}

/** A shopping item's quantity; a whole number gets − and +. */
@Composable
private fun QuantityTag(vm: TaskListViewModel, task: TaskRow) {
    val count = ShoppingEntry.count(task.quantity)
    if (count != null && !task.done) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.setQuantity(task.id, ShoppingEntry.step(task.quantity, -1)) }) {
                Icon(Icons.Filled.Remove, "One fewer", tint = DoableColors.Muted)
            }
            Text(task.quantity ?: "$count", fontWeight = FontWeight.SemiBold)
            IconButton(onClick = { vm.setQuantity(task.id, ShoppingEntry.step(task.quantity, 1)) }) {
                Icon(Icons.Filled.Add, "One more", tint = DoableColors.Muted)
            }
        }
    } else if (task.quantity != null) {
        Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Text(task.quantity, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
        }
    } else if (!task.done) {
        IconButton(onClick = { vm.setQuantity(task.id, "2") }) {
            Icon(Icons.Filled.Add, "Add a quantity", tint = DoableColors.Muted)
        }
    }
}

@Composable
internal fun AddTaskBar(
    tint: Color,
    shopping: Boolean = false,
    suggest: suspend (String) -> List<Pair<String, String?>> = { emptyList() },
    onAdd: (String, String?) -> Unit,
) {
    // A field state rather than a String: clearing it empties what the keyboard edits at once, so a
    // late autocorrect cannot bring the added text back.
    val field = rememberTextFieldState()
    val text = field.text.toString()
    var suggestions by remember { mutableStateOf<List<Pair<String, String?>>>(emptyList()) }
    LaunchedEffect(text, shopping) {
        suggestions = if (shopping && text.isNotBlank()) {
            val (name, _) = ShoppingEntry.parse(text)
            runCatching { suggest(name) }.getOrDefault(emptyList())
        } else emptyList()
    }
    fun submit() {
        // Read now, not at the last recomposition: the keyboard may have just changed the text.
        val typed = field.text.toString()
        if (typed.isNotBlank()) onAdd(typed.trim(), null)
        field.clearText()
    }
    Surface(color = tint) {
      // Edge to edge: keep the field above the navigation bar (gestures or buttons) and the keyboard,
      // while the bar's colour still runs underneath them.
      Column(Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))) {
        if (suggestions.isNotEmpty()) {
            // Items bought before: tap to add with the quantity used last time, or the one typed now.
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                suggestions.forEach { (name, qty) ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        tonalElevation = 3.dp,
                        modifier = Modifier.clickable {
                            val typed = ShoppingEntry.parse(field.text.toString()).second
                            onAdd(name, typed ?: qty)
                            field.clearText()
                        },
                    ) {
                        Text(
                            name + (qty?.let { " · $it" } ?: ""),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth().padding(12.dp).padding(bottom = 8.dp),
        ) {
            TextField(
                state = field,
                leadingIcon = { Icon(Icons.Filled.Add, null, tint = DoableColors.Accent) },
                placeholder = { Text(if (shopping) "Add an item, e.g. milk 2" else "Add a task") },
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                onKeyboardAction = { submit() },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
      }
    }
}

@Composable
private fun SettingSwitch(label: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = DoableColors.Muted)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun MenuItem(label: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, onClick = onClick)
}


/** The top bar while tasks are selected: how many, and what to do with them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionBar(
    count: Int,
    onClose: () -> Unit,
    onSelectAll: () -> Unit,
    onImportant: () -> Unit,
    onMove: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.inverseSurface,
            titleContentColor = MaterialTheme.colorScheme.inverseOnSurface,
            navigationIconContentColor = MaterialTheme.colorScheme.inverseOnSurface,
            actionIconContentColor = MaterialTheme.colorScheme.inverseOnSurface,
        ),
        navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Cancel selection") } },
        title = { Text("$count") },
        actions = {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Selection options") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    MenuItem("Select all") { menu = false; onSelectAll() }
                    MenuItem("Mark as important") { menu = false; onImportant() }
                    MenuItem("Move") { menu = false; onMove() }
                    MenuItem("Copy") { menu = false; onCopy() }
                    DropdownMenuItem(
                        text = { Text("Delete tasks", color = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; onDelete() },
                    )
                }
            }
        },
    )
}
