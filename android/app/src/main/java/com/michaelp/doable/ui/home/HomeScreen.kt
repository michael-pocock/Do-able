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
import com.michaelp.doable.data.ListRow
import com.michaelp.doable.data.Repository
import com.michaelp.doable.data.SmartCounts
import com.michaelp.doable.sync.SyncEngine
import com.michaelp.doable.ui.tasks.ListKind
import com.michaelp.doable.ui.theme.DoableColors

@Composable
fun HomeScreen(app: DoableApp, openList: (ListKind, String?) -> Unit) {
    val repo = app.container.repo
    val lists by remember { repo.lists() }.collectAsState(initial = emptyList())
    val counts by remember { repo.smartCounts() }.collectAsState(initial = SmartCounts(0, 0, 0))
    val sync by app.container.sync.state.collectAsState()
    val pending by remember { repo.dao.observeOutboxSize() }.collectAsState(initial = 0)
    val userName by remember { repo.dao.observeMeta(Repository.META_USER_NAME) }.collectAsState(initial = null)
    var newList by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }

    val inbox = lists.firstOrNull { it.inboxOf != null }
    val others = lists.filter { it.inboxOf == null }

    Scaffold { padding ->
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
                        Text("Do-able", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(syncLabel(sync, pending), style = MaterialTheme.typography.bodySmall, color = DoableColors.Muted)
                    }
                    IconButton(onClick = { openList(ListKind.SEARCH, null) }) { Icon(Icons.Filled.Search, "Search") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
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
            items(others, key = { it.id }) { list -> ListRowItem(list) { openList(ListKind.LIST, list.id) } }
            item {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { newList = true }.padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Add, null, tint = DoableColors.Accent)
                    Spacer(Modifier.width(14.dp))
                    Text("New list", color = DoableColors.Accent, style = MaterialTheme.typography.bodyLarge)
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

@Composable
private fun ListRowItem(list: ListRow, onClick: () -> Unit) {
    val shared = list.memberCount > 1
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (list.icon != null) Text(list.icon) else Icon(Icons.AutoMirrored.Filled.List, null, tint = if (shared) DoableColors.Shared else DoableColors.Accent)
        Text(list.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (shared) Icon(Icons.Filled.Group, "Shared", tint = DoableColors.Shared, modifier = Modifier.size(18.dp))
        if (list.openCount > 0) Text("${list.openCount}", color = DoableColors.Muted, style = MaterialTheme.typography.bodyMedium)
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
