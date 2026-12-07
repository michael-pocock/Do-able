package com.michaelp.doable.ui.tasks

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.michaelp.doable.DoableApp
import com.michaelp.doable.data.Repository
import com.michaelp.doable.data.TaskRow
import com.michaelp.doable.ui.Format
import com.michaelp.doable.ui.home.NameDialog
import com.michaelp.doable.ui.theme.DoableColors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.time.LocalDate
import java.time.temporal.ChronoUnit

enum class ListKind { MY_DAY, IMPORTANT, PLANNED, LIST, SEARCH }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskListScreen(
    app: DoableApp,
    kind: ListKind,
    listId: String?,
    back: () -> Unit,
    openTask: (String) -> Unit,
    openShare: (String) -> Unit = {},
) {
    val repo = app.container.repo
    val dao = repo.dao
    val today = remember { repo.today() }
    var query by rememberSaveable { mutableStateOf("") }

    val list by remember(listId) { listId?.let(dao::observeList) ?: flowOf(null) }.collectAsState(initial = null)
    val pref by remember(listId) { listId?.let(dao::observeListPref) ?: flowOf(null) }.collectAsState(initial = null)
    val members by remember { repo.lists() }.collectAsState(initial = emptyList())
    val shared = members.firstOrNull { it.id == listId }?.let { it.memberCount > 1 } == true
    val myId by remember { dao.observeMeta(Repository.META_USER_ID) }.collectAsState(initial = null)

    val tasksFlow: Flow<List<TaskRow>> = remember(kind, listId, query) {
        when (kind) {
            ListKind.MY_DAY -> dao.observeMyDay(today)
            ListKind.IMPORTANT -> dao.observeImportant(today)
            ListKind.PLANNED -> dao.observePlanned(today)
            ListKind.LIST -> dao.observeListTasks(listId ?: "", today)
            ListKind.SEARCH -> if (query.isBlank()) flowOf(emptyList()) else dao.search("%" + query.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%", today)
        }
    }
    val tasks by tasksFlow.collectAsState(initial = emptyList())

    val title = when (kind) {
        ListKind.MY_DAY -> "My Day"
        ListKind.IMPORTANT -> "Important"
        ListKind.PLANNED -> "Planned"
        ListKind.LIST -> list?.name ?: ""
        ListKind.SEARCH -> "Search"
    }
    val tint = when {
        kind == ListKind.MY_DAY -> DoableColors.MyDayTint
        shared -> DoableColors.SharedTint
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }
    val showList = kind != ListKind.LIST
    val showCompleted = pref?.showCompleted ?: true
    var completedOpen by rememberSaveable { mutableStateOf(true) }
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    // Changes the server kept instead of ours.
    val notice by remember { dao.observeNotice() }.collectAsState(initial = null)
    LaunchedEffect(notice?.id) {
        val n = notice ?: return@LaunchedEffect
        snackbar.showSnackbar(n.text)
        dao.dismissNotice(n.id)
    }

    // A deleted list (by its owner, elsewhere) closes.
    LaunchedEffect(list?.deleted) { if (list?.deleted == true) back() }

    Scaffold(
        containerColor = tint,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = tint),
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    if (kind == ListKind.SEARCH) {
                        TextField(
                            value = query,
                            onValueChange = { query = it },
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
                    if (kind == ListKind.LIST && list != null && list?.inboxOf == null) {
                        IconButton(onClick = { openShare(listId!!) }) {
                            Icon(Icons.Filled.PersonAdd, if (shared) "Sharing" else "Share list", tint = if (shared) DoableColors.Shared else LocalContentColor.current)
                        }
                    }
                    if (kind == ListKind.LIST && list != null) {
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "List options") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(if (showCompleted) "Hide completed tasks" else "Show completed tasks") },
                                    onClick = { menu = false; app.launchIo { repo.setShowCompleted(listId!!, !showCompleted) } },
                                )
                                if (list?.inboxOf == null) {
                                    DropdownMenuItem(text = { Text("Rename list") }, onClick = { menu = false; rename = true })
                                    if (list?.ownerId == myId) {
                                        DropdownMenuItem(text = { Text("Delete list") }, onClick = { menu = false; confirmDelete = true })
                                    }
                                }
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (kind != ListKind.SEARCH) AddTaskBar(tint) { text ->
                app.launchIo {
                    val target = listId ?: repo.dao.inbox()?.id ?: return@launchIo
                    repo.addTask(
                        listId = target,
                        title = text,
                        important = kind == ListKind.IMPORTANT,
                        due = if (kind == ListKind.PLANNED) today else null,
                        myDay = kind == ListKind.MY_DAY,
                    )
                }
            }
        },
    ) { padding ->
        val open = tasks.filter { !it.done }
        val done = tasks.filter { it.done }
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (kind != ListKind.SEARCH) {
                item {
                    Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        if (kind == ListKind.MY_DAY) {
                            Text(Format.longDate(LocalDate.parse(today)), color = DoableColors.Muted)
                        }
                    }
                }
            }
            if (kind == ListKind.PLANNED) {
                plannedGroups(open, LocalDate.parse(today)).forEach { (label, rows) ->
                    item(key = "h-$label") { SectionHeader(label) }
                    items(rows, key = { it.id }) { TaskCard(app, it, showList, openTask) }
                }
            } else {
                items(open, key = { it.id }) { TaskCard(app, it, showList, openTask) }
                if (done.isNotEmpty() && (showCompleted || kind != ListKind.LIST)) {
                    item(key = "completed") {
                        Row(
                            Modifier.clickable { completedOpen = !completedOpen }.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(if (completedOpen) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null)
                            Text("Completed ${done.size}", fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (completedOpen) items(done, key = { it.id }) { TaskCard(app, it, showList, openTask) }
                }
            }
        }
    }

    if (rename && list != null) {
        NameDialog("Rename list", list!!.name, onDismiss = { rename = false }) { name ->
            rename = false
            app.launchIo { repo.renameList(listId!!, name) }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete “${list?.name}”?") },
            text = { Text(if (shared) "Everyone it is shared with loses it too." else "Its tasks are deleted with it.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    app.launchIo { repo.deleteList(listId!!) }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskCard(app: DoableApp, task: TaskRow, showList: Boolean, openTask: (String) -> Unit) {
    val repo = app.container.repo
    Surface(shape = RoundedCornerShape(12.dp), tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.clickable { openTask(task.id) }.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CheckCircle(task.done) { app.launchIo { repo.setCompleted(task.id, !task.done) } }
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(
                    task.title,
                    style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (task.done) TextDecoration.LineThrough else null,
                    color = if (task.done) DoableColors.Muted else MaterialTheme.colorScheme.onSurface,
                )
                val meta = buildList {
                    if (showList) add(task.listName to null)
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
            IconButton(onClick = { app.launchIo { repo.setImportant(task.id, !task.important) } }) {
                if (task.important) Icon(Icons.Filled.Star, "Remove importance", tint = DoableColors.Star)
                else Icon(Icons.Outlined.StarOutline, "Mark as important", tint = DoableColors.Muted)
            }
        }
    }
}

@Composable
private fun AddTaskBar(tint: Color, onAdd: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    fun submit() {
        if (text.isNotBlank()) onAdd(text.trim())
        text = ""
    }
    Surface(color = tint, modifier = Modifier.imePadding()) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth().padding(12.dp).padding(bottom = 8.dp),
        ) {
            TextField(
                value = text,
                onValueChange = { text = it },
                leadingIcon = { Icon(Icons.Filled.Add, null, tint = DoableColors.Accent) },
                placeholder = { Text("Add a task") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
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
