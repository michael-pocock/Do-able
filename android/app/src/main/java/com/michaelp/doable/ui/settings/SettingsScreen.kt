package com.michaelp.doable.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.michaelp.doable.DoableApp
import com.michaelp.doable.data.Repository
import com.michaelp.doable.net.HaSocket
import com.michaelp.doable.sync.DefaultSharing
import com.michaelp.doable.sync.Person
import com.michaelp.doable.ui.theme.DoableColors
import com.michaelp.doable.update.AppUpdater
import androidx.compose.material3.TextButton
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Settings: Microsoft To Do sync, and who new lists are shared with. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: DoableApp, back: () -> Unit, openMicrosoft: () -> Unit) {
    val sync = app.container.sync
    val scope = rememberCoroutineScope()
    val connection by app.container.socket.status.collectAsState()
    val online = connection == HaSocket.Status.Connected
    val cached by remember { app.container.repo.dao.observeMeta(Repository.META_USERS) }.collectAsState(initial = null)
    val myId by remember { app.container.repo.dao.observeMeta(Repository.META_USER_ID) }.collectAsState(initial = null)
    val people = Person.parse(cached).filter { it.id != myId }
    var sharing by remember { mutableStateOf<DefaultSharing?>(null) }
    // Shared-activity notifications through the HA Companion app; both on unless switched off.
    var notifyAssigned by remember { mutableStateOf<Boolean?>(null) }
    var notifyCompleted by remember { mutableStateOf<Boolean?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(online) {
        if (!online) return@LaunchedEffect
        runCatching { sync.users() }
        runCatching { sync.settings() }
            .onSuccess { s ->
                sharing = DefaultSharing.parse(s)
                notifyAssigned = s.flag(NOTIFY_ASSIGNED)
                notifyCompleted = s.flag(NOTIFY_COMPLETED)
                error = null
            }
            .onFailure { error = "Couldn't load your settings." }
    }

    fun saveFlag(key: String, value: Boolean, set: (Boolean?) -> Unit, before: Boolean?) {
        set(value)
        scope.launch {
            runCatching { sync.setSettings(mapOf(key to JsonPrimitive(value))) }
                .onSuccess { error = null }
                .onFailure { set(before); error = "Couldn't save. Connect to Home Assistant and try again." }
        }
    }

    fun save(next: DefaultSharing) {
        val before = sharing
        sharing = next
        scope.launch {
            runCatching { sync.setDefaultSharing(next) }
                .onSuccess { error = null }
                .onFailure { sharing = before; error = "Couldn't save. Connect to Home Assistant and try again." }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = openMicrosoft).padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Microsoft To Do sync", style = MaterialTheme.typography.bodyLarge)
                        Text("Link your account and choose which lists sync", style = MaterialTheme.typography.bodySmall, color = DoableColors.Muted)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                }
                HorizontalDivider()
            }
            item { SectionTitle("App") }
            item {
                val updater = app.container.updater
                val updateState by updater.state.collectAsState()
                var checking by remember { mutableStateOf(false) }
                var outcome by remember { mutableStateOf<String?>(null) }
                val available = updateState as? AppUpdater.State.Available
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 20.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Do-able ${updater.currentVersion}", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            when {
                                checking -> "Checking…"
                                available != null -> "Version ${available.release.version} is available"
                                else -> outcome ?: "Updates are checked when the app opens"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = DoableColors.Muted,
                        )
                    }
                    if (available != null) {
                        TextButton(onClick = { app.launchIo { updater.install(available.release) } }) { Text("Update") }
                    } else {
                        TextButton(enabled = !checking, onClick = {
                            checking = true
                            scope.launch {
                                outcome = when (updater.check(force = true)) {
                                    AppUpdater.Outcome.UP_TO_DATE -> "You have the latest version"
                                    AppUpdater.Outcome.AVAILABLE -> null
                                    AppUpdater.Outcome.FAILED -> "Couldn't check. Try again when you're online"
                                    AppUpdater.Outcome.NOT_UPDATABLE -> "Test builds don't update themselves"
                                }
                                checking = false
                            }
                        }) { Text("Check for updates") }
                    }
                }
                HorizontalDivider()
            }
            item { SectionTitle("Notifications") }
            item {
                SwitchRow(
                    "When a task is assigned to me",
                    "Sent to the Home Assistant app on your phone.",
                    notifyAssigned, online,
                ) { saveFlag(NOTIFY_ASSIGNED, it, { v -> notifyAssigned = v }, notifyAssigned) }
            }
            item {
                SwitchRow(
                    "When someone completes a task in a shared list",
                    "Tasks ticked off close together come as one notification.",
                    notifyCompleted, online,
                ) { saveFlag(NOTIFY_COMPLETED, it, { v -> notifyCompleted = v }, notifyCompleted) }
                HorizontalDivider(Modifier.padding(top = 8.dp))
            }
            item {
                Text(
                    "Sharing new lists",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = DoableColors.Accent,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp),
                )
            }
            val current = sharing
            if (current == null) {
                item {
                    Text(
                        error ?: if (online) "Loading…" else "Connect to Home Assistant to change this.",
                        color = DoableColors.Muted,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            } else {
                item {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp)
                            .clickable(enabled = online) { save(current.copy(enabled = !current.enabled)) }
                            .padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Share new lists automatically", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Lists you make are shared with the people below. Lists from Microsoft To Do aren't.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DoableColors.Muted,
                            )
                        }
                        Switch(checked = current.enabled, onCheckedChange = { save(current.copy(enabled = it)) }, enabled = online)
                    }
                }
                if (people.isEmpty()) {
                    item {
                        Text("Nobody else is in your Home Assistant yet.", color = DoableColors.Muted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                    }
                }
                items(people, key = { it.id }) { person ->
                    val checked = person.id in current.userIds
                    fun toggle() = save(current.copy(userIds = if (checked) current.userIds - person.id else current.userIds + person.id))
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .clickable(enabled = online && current.enabled) { toggle() }
                            .padding(start = 36.dp, end = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            person.name,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (current.enabled) MaterialTheme.colorScheme.onSurface else DoableColors.Muted,
                            modifier = Modifier.weight(1f),
                        )
                        Checkbox(checked = checked, onCheckedChange = { toggle() }, enabled = online && current.enabled)
                    }
                }
                error?.let { item { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(20.dp)) } }
            }
        }
    }
}

private const val NOTIFY_ASSIGNED = "notify_assigned"
private const val NOTIFY_COMPLETED = "notify_completed"

/** A yes/no setting that is on unless it was switched off. */
private fun JsonObject.flag(key: String): Boolean =
    runCatching { this[key]?.jsonPrimitive?.booleanOrNull }.getOrNull() ?: true

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = DoableColors.Accent,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp),
    )
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean?, online: Boolean, onChange: (Boolean) -> Unit) {
    val enabled = online && checked != null
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .clickable(enabled = enabled) { onChange(checked != true) }
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = DoableColors.Muted)
        }
        Switch(checked = checked == true, onCheckedChange = onChange, enabled = enabled)
    }
}
