package com.michaelp.doable.ui.detail

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.michaelp.doable.DoableApp
import com.michaelp.doable.reminders.ReminderScheduler
import com.michaelp.doable.data.StepEntity
import com.michaelp.doable.ui.Format
import com.michaelp.doable.ui.Repeat
import com.michaelp.doable.ui.tasks.CheckCircle
import com.michaelp.doable.ui.theme.DoableColors
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import com.michaelp.doable.data.Repository
import com.michaelp.doable.sync.Person as HaPerson

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskDetailScreen(app: DoableApp, taskId: String, back: () -> Unit) {
    val repo = app.container.repo
    val dao = repo.dao
    val task by remember(taskId) { dao.observeTask(taskId) }.collectAsState(initial = null)
    val steps by remember(taskId) { dao.observeSteps(taskId) }.collectAsState(initial = emptyList())
    val myDay by remember(taskId) { dao.observeMyDayEntry(taskId) }.collectAsState(initial = null)
    val reminder by remember(taskId) { dao.observeReminder(taskId) }.collectAsState(initial = null)
    val lists by remember { repo.lists() }.collectAsState(initial = emptyList())
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(task) {
        if (task != null) loaded = true else if (loaded) back() // deleted elsewhere
    }
    val t = task ?: return

    var pickDue by remember { mutableStateOf(false) }
    var pickReminder by remember { mutableStateOf(false) }
    var repeatMenu by remember { mutableStateOf(false) }
    var moveMenu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val inMyDay = myDay?.date == repo.today()
    val listName = lists.firstOrNull { it.id == t.listId }?.name ?: ""
    val shopping = lists.firstOrNull { it.id == t.listId }?.kind == "shopping"
    val listMembers by remember(t.listId) { dao.observeMembers(t.listId) }.collectAsState(initial = emptyList())
    val usersJson by remember { dao.observeMeta(Repository.META_USERS) }.collectAsState(initial = null)
    val myId by remember { dao.observeMeta(Repository.META_USER_ID) }.collectAsState(initial = null)
    val names = remember(usersJson) { HaPerson.parse(usersJson).associate { it.id to it.name } }
    var assignMenu by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = { Text(listName, style = MaterialTheme.typography.titleMedium) },
                actions = {
                    Box {
                        IconButton(onClick = { moveMenu = true }) { Icon(Icons.Filled.SwapHoriz, "Move to another list") }
                        DropdownMenu(expanded = moveMenu, onDismissRequest = { moveMenu = false }) {
                            lists.filter { it.id != t.listId }.forEach { l ->
                                DropdownMenuItem(text = { Text(l.name) }, onClick = {
                                    moveMenu = false
                                    app.launchIo { repo.moveTask(t.id, l.id) }
                                })
                            }
                        }
                    }
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Delete task") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CheckCircle(t.done) { app.launchIo { repo.setCompleted(t.id, !t.done) } }
                    EditableText(
                        value = t.title,
                        modifier = Modifier.weight(1f),
                        strike = t.done,
                        onCommit = { if (it.isNotBlank()) app.launchIo { repo.setTitle(t.id, it.trim()) } },
                    )
                    IconButton(onClick = { app.launchIo { repo.setImportant(t.id, !t.important) } }) {
                        if (t.important) Icon(Icons.Filled.Star, "Remove importance", tint = DoableColors.Star)
                        else Icon(Icons.Outlined.StarOutline, "Mark as important", tint = DoableColors.Muted)
                    }
                }
                if (!shopping) {
                    steps.forEach { step -> StepRow(app, step) }
                    AddStepField { title -> app.launchIo { repo.addStep(t.id, title) } }
                }
            }

            if (shopping) {
                Card { QuantityField(t.quantity) { app.launchIo { repo.setQuantity(t.id, it) } } }
            }

            // Shared lists: assign the task to one of the list's members.
            if (listMembers.size > 1 || t.assignee != null) Card {
                fun name(id: String) = if (id == myId) "me" else names[id] ?: "someone"
                Box {
                    Option(
                        Icons.Filled.Person,
                        t.assignee?.let { "Assigned to " + name(it) } ?: "Assign to",
                        t.assignee != null,
                        onClear = t.assignee?.let { { app.launchIo { repo.setAssignee(t.id, null) } } },
                    ) { assignMenu = true }
                    DropdownMenu(expanded = assignMenu, onDismissRequest = { assignMenu = false }) {
                        listMembers.sortedBy { if (it.userId == myId) "" else names[it.userId] ?: it.userId }.forEach { m ->
                            DropdownMenuItem(
                                text = { Text(if (m.userId == myId) "Me" else names[m.userId] ?: "Someone") },
                                onClick = { assignMenu = false; app.launchIo { repo.setAssignee(t.id, m.userId) } },
                            )
                        }
                    }
                }
            }

            if (!shopping) Card {
                Option(Icons.Filled.WbSunny, if (inMyDay) "Added to My Day" else "Add to My Day", inMyDay,
                    onClear = if (inMyDay) ({ app.launchIo { repo.setInMyDay(t.id, false) } }) else null) {
                    if (!inMyDay) app.launchIo { repo.setInMyDay(t.id, true) }
                }
            }

            if (!shopping) Card {
                Option(Icons.Filled.Notifications, Format.reminder(reminder?.remindAt) ?: "Remind me", reminder != null,
                    onClear = reminder?.let { { app.launchIo { repo.setReminder(t.id, null) } } }) { pickReminder = true }
                HorizontalDivider()
                Option(Icons.Filled.CalendarMonth, Format.due(t.due) ?: "Add due date", t.due != null,
                    onClear = t.due?.let { { app.launchIo { repo.setDue(t.id, null) } } }) { pickDue = true }
                HorizontalDivider()
                Box {
                    Option(Icons.Filled.Repeat, Format.repeat(t.recurrence) ?: "Repeat", t.recurrence != null,
                        onClear = t.recurrence?.let { { app.launchIo { repo.setRecurrence(t.id, null) } } }) { repeatMenu = true }
                    DropdownMenu(expanded = repeatMenu, onDismissRequest = { repeatMenu = false }) {
                        Repeat.choices.forEach { (rule, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                repeatMenu = false
                                app.launchIo {
                                    repo.setRecurrence(t.id, rule)
                                    // A repeat needs a start; To Do uses today.
                                    if (rule != null && t.due == null) repo.setDue(t.id, LocalDate.now())
                                }
                            })
                        }
                    }
                }
            }

            Card {
                NotesField(t.notes) { app.launchIo { repo.setNotes(t.id, it) } }
            }

            Text(
                "Created " + (Format.parseDate(t.createdAt.take(10))?.let(Format::longDate) ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = DoableColors.Muted,
                modifier = Modifier.padding(8.dp),
            )
        }
    }

    if (pickDue) {
        DateDialog(Format.parseDate(t.due) ?: LocalDate.now(), onDismiss = { pickDue = false }) { date ->
            pickDue = false
            app.launchIo { repo.setDue(t.id, date) }
        }
    }
    val context = LocalContext.current
    // A reminder rings as a notification at its time: ask for both the first time one is set,
    // the exact-alarm setting straight after the notification prompt is answered.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) ReminderScheduler.askForExactAlarms(context)
    }
    if (pickReminder) {
        ReminderDialog(onDismiss = { pickReminder = false }) { at ->
            pickReminder = false
            app.launchIo { repo.setReminder(t.id, at) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                ReminderScheduler.askForExactAlarms(context)
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete “${t.title}”?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    app.launchIo { repo.deleteTask(t.id) }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(14.dp), tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth()) {
        Column { content() }
    }
}

@Composable
private fun Option(icon: ImageVector, label: String, on: Boolean, onClear: (() -> Unit)?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val color = if (on) DoableColors.Accent else DoableColors.Muted
        Icon(icon, null, tint = color)
        Text(label, color = color, modifier = Modifier.weight(1f))
        if (onClear != null) IconButton(onClick = onClear) { Icon(Icons.Filled.Close, "Remove", tint = DoableColors.Muted) }
    }
}

/** Plain text that saves when editing ends (Done or leaving the field). */
@Composable
private fun EditableText(value: String, modifier: Modifier, strike: Boolean = false, onCommit: (String) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    TextField(
        value = text,
        onValueChange = { text = it.replace("\n", "") },
        textStyle = MaterialTheme.typography.titleLarge.copy(textDecoration = if (strike) TextDecoration.LineThrough else null),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (text != value) onCommit(text) }),
        colors = transparentColors(),
        modifier = modifier.onFocusLost { if (text != value) onCommit(text) },
    )
}

@Composable
private fun StepRow(app: DoableApp, step: StepEntity) {
    val repo = app.container.repo
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp)) {
        CheckCircle(step.done) { app.launchIo { repo.setStepDone(step.id, !step.done) } }
        var text by remember(step.title) { mutableStateOf(step.title) }
        TextField(
            value = text,
            onValueChange = { text = it.replace("\n", "") },
            textStyle = MaterialTheme.typography.bodyLarge.copy(textDecoration = if (step.done) TextDecoration.LineThrough else null),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank() && text != step.title) app.launchIo { repo.setStepTitle(step.id, text.trim()) } }),
            colors = transparentColors(),
            modifier = Modifier.weight(1f).onFocusLost { if (text.isNotBlank() && text != step.title) app.launchIo { repo.setStepTitle(step.id, text.trim()) } },
        )
        IconButton(onClick = { app.launchIo { repo.deleteStep(step.id) } }) { Icon(Icons.Filled.Close, "Delete step", tint = DoableColors.Muted) }
    }
}

@Composable
private fun AddStepField(onAdd: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    TextField(
        value = text,
        onValueChange = { text = it },
        leadingIcon = { Icon(Icons.Filled.Add, null, tint = DoableColors.Accent) },
        placeholder = { Text(if (text.isEmpty()) "Add step" else "Next step") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = {
            if (text.isNotBlank()) onAdd(text.trim())
            text = ""
        }),
        colors = transparentColors(),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun QuantityField(value: String?, onCommit: (String?) -> Unit) {
    var text by remember(value) { mutableStateOf(value ?: "") }
    fun commit() { if (text.trim() != (value ?: "")) onCommit(text.trim().ifEmpty { null }) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it.replace("\n", "").take(32) },
        label = { Text("Quantity") },
        placeholder = { Text("e.g. 2 or 16 oz") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { commit() }),
        modifier = Modifier.fillMaxWidth().padding(8.dp).onFocusLost { commit() },
    )
}

@Composable
private fun NotesField(value: String, onCommit: (String) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        placeholder = { Text("Add note") },
        minLines = 3,
        modifier = Modifier.fillMaxWidth().padding(8.dp).onFocusLost { if (text != value) onCommit(text) },
    )
}

@Composable
private fun transparentColors() = TextFieldDefaults.colors(
    focusedContainerColor = Color.Transparent,
    unfocusedContainerColor = Color.Transparent,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
)

@Composable
private fun Modifier.onFocusLost(action: () -> Unit): Modifier {
    val hadFocus = remember { booleanArrayOf(false) }
    return this.onFocusChanged { state ->
        if (hadFocus[0] && !state.isFocused) action()
        hadFocus[0] = state.isFocused
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateDialog(initial: LocalDate, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) } ?: onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    ) { DatePicker(state = state) }
}

/** Date, then time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderDialog(onDismiss: () -> Unit, onPick: (OffsetDateTime) -> Unit) {
    var date by remember { mutableStateOf<LocalDate?>(null) }
    val d = date
    if (d == null) {
        DateDialog(LocalDate.now(), onDismiss) { date = it }
    } else {
        val now = LocalTime.now().plusHours(1)
        val time = rememberTimePickerState(initialHour = now.hour, initialMinute = 0)
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Remind me at") },
            text = { TimePicker(state = time) },
            confirmButton = {
                TextButton(onClick = {
                    val at = d.atTime(time.hour, time.minute).atZone(ZoneId.systemDefault()).toOffsetDateTime()
                    onPick(at)
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
    }
}
