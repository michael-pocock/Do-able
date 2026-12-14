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
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.michaelp.doable.DoableApp
import com.michaelp.doable.ui.tasks.SwipeComplete
import com.michaelp.doable.ui.theme.DoableColors
import com.michaelp.doable.update.AppUpdater
import androidx.compose.material3.TextButton

/** Settings: Microsoft To Do sync, and who new lists are shared with. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: DoableApp, back: () -> Unit, openMicrosoft: () -> Unit) {
    val vm = viewModel { SettingsViewModel(app) }
    val online by vm.online.collectAsStateWithLifecycle()
    val people by vm.people.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val sharing = state.sharing
    val notifyAssigned = state.notifyAssigned
    val notifyCompleted = state.notifyCompleted
    val error = state.error
    val swipe by vm.swipe.collectAsStateWithLifecycle()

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
                val updater = vm.updater
                val updateState by updater.state.collectAsStateWithLifecycle()
                val check by vm.update.collectAsStateWithLifecycle()
                val checking = check.checking
                val outcome = check.outcome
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
                        TextButton(onClick = { vm.install(available.release) }) { Text("Update") }
                    } else {
                        TextButton(enabled = !checking, onClick = vm::checkForUpdate) { Text("Check for updates") }
                    }
                }
                HorizontalDivider()
            }
            item {
                // Kept on this phone, so it works offline and suits the hand you hold it in.
                Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 8.dp)) {
                    Text("Complete a task by swiping", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Swipe a task across to tick it off, or back on. Set on this phone only.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DoableColors.Muted,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SwipeComplete.entries.forEach { option ->
                            Row(
                                Modifier.clickable { vm.setSwipe(option) }.padding(end = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = swipe == option, onClick = { vm.setSwipe(option) })
                                Text(option.label)
                            }
                        }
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
                ) { vm.setNotifyAssigned(it) }
            }
            item {
                SwitchRow(
                    "When someone completes a task in a shared list",
                    "Tasks ticked off close together come as one notification.",
                    notifyCompleted, online,
                ) { vm.setNotifyCompleted(it) }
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
                            .clickable(enabled = online) { vm.saveSharing(current.copy(enabled = !current.enabled)) }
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
                        Switch(checked = current.enabled, onCheckedChange = { vm.saveSharing(current.copy(enabled = it)) }, enabled = online)
                    }
                }
                if (people.isEmpty()) {
                    item {
                        Text("Nobody else is in your Home Assistant yet.", color = DoableColors.Muted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                    }
                }
                items(people, key = { it.id }) { person ->
                    val checked = person.id in current.userIds
                    fun toggle() = vm.saveSharing(current.copy(userIds = if (checked) current.userIds - person.id else current.userIds + person.id))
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
