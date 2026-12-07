package com.michaelp.doable.ui.share

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.michaelp.doable.DoableApp
import com.michaelp.doable.data.Repository
import com.michaelp.doable.net.CommandException
import com.michaelp.doable.net.HaSocket
import com.michaelp.doable.sync.Person
import com.michaelp.doable.ui.theme.DoableColors
import kotlinx.coroutines.launch

/** Who has a list (docs/designs/Share.dc.html). Owners can add and remove people. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareScreen(app: DoableApp, listId: String, back: () -> Unit) {
    val dao = app.container.repo.dao
    val sync = app.container.sync
    val list by remember(listId) { dao.observeList(listId) }.collectAsState(initial = null)
    val members by remember(listId) { dao.observeMembers(listId) }.collectAsState(initial = emptyList())
    val myId by remember { dao.observeMeta(Repository.META_USER_ID) }.collectAsState(initial = null)
    val cached by remember { dao.observeMeta(Repository.META_USERS) }.collectAsState(initial = null)
    val connection by app.container.socket.status.collectAsState()
    val online = connection == HaSocket.Status.Connected
    val people = Person.parse(cached)
    val names = people.associate { it.id to it.name }
    val scope = rememberCoroutineScope()

    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmStop by remember { mutableStateOf(false) }

    val isOwner = list?.ownerId != null && list?.ownerId == myId
    val memberIds = members.map { it.userId }.toSet()
    val others = members.filter { it.role != "owner" }.map { it.userId }
    val candidates = people.filter { it.id !in memberIds }

    // Refresh the household list whenever we are online.
    LaunchedEffect(online) { if (online) runCatching { sync.users() } }

    fun change(newMembers: List<String>, expose: Boolean? = null) {
        busy = true
        error = null
        scope.launch {
            try {
                sync.share(listId, newMembers, expose)
            } catch (e: CommandException) {
                error = when (e.code) {
                    "not_owner" -> "Only the owner can change who has this list."
                    "unknown_user" -> "That person is no longer a Home Assistant user."
                    else -> "Home Assistant refused the change (${e.code})."
                }
            } catch (e: Exception) {
                error = "Connect to Home Assistant to change sharing."
            } finally {
                busy = false
            }
        }
    }

    Scaffold(
        containerColor = DoableColors.SharedTint,
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    Column {
                        Text("Share", style = MaterialTheme.typography.titleMedium)
                        Text(list?.name ?: "", style = MaterialTheme.typography.bodySmall, color = DoableColors.Muted)
                    }
                },
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = DoableColors.SharedTint),
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!online) Text("Offline. Sharing changes need a connection to Home Assistant.", color = DoableColors.Muted)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            Heading("Members")
            Card {
                members.forEachIndexed { i, m ->
                    if (i > 0) HorizontalDivider()
                    val name = if (m.userId == myId) "You" else names[m.userId] ?: "Someone"
                    val detail = if (m.role == "owner") "Owner" else "Member · can add, edit and complete"
                    PersonRow(
                        initial = names[m.userId]?.take(1)?.uppercase() ?: "?",
                        name = name,
                        detail = detail,
                        action = if (isOwner && m.role != "owner") "Remove" else null,
                        enabled = online && !busy,
                    ) { change(others - m.userId) }
                }
            }

            if (isOwner) {
                Heading("Add from Home Assistant")
                Card {
                    if (candidates.isEmpty()) {
                        Text(
                            if (people.isEmpty()) "Connect to see the people in your Home Assistant." else "Everyone already has this list.",
                            color = DoableColors.Muted,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                    candidates.forEachIndexed { i, p ->
                        if (i > 0) HorizontalDivider()
                        PersonRow(p.initial, p.name, "HA user", "Add", enabled = online && !busy) { change(others + p.id) }
                    }
                }
                Text(
                    "Only Home Assistant users appear here. To share with someone new, add them under Settings, People in Home Assistant.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DoableColors.Muted,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )

                Heading("Home Assistant")
                Card {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Show as a to-do list in Home Assistant")
                            Text(
                                "For voice, automations and dashboards. Anyone with a Home Assistant login can see it there.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DoableColors.Muted,
                            )
                        }
                        Switch(
                            checked = list?.exposeEntity == true,
                            enabled = online && !busy,
                            onCheckedChange = { change(others, expose = it) },
                        )
                    }
                }

                if (others.isNotEmpty()) {
                    TextButton(
                        onClick = { confirmStop = true },
                        enabled = online && !busy,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    ) { Text("Stop sharing", color = MaterialTheme.colorScheme.error) }
                }
            } else {
                Text(
                    "Only the owner can change who has this list.",
                    color = DoableColors.Muted,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        }
    }

    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("Stop sharing “${list?.name}”?") },
            text = { Text("Everyone else loses the list from their phones. You keep it.") },
            confirmButton = { TextButton(onClick = { confirmStop = false; change(emptyList()) }) { Text("Stop sharing") } },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = DoableColors.Muted,
        modifier = Modifier.padding(start = 8.dp, top = 12.dp),
    )
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) { Column { content() } }
}

@Composable
private fun PersonRow(initial: String, name: String, detail: String, action: String?, enabled: Boolean, onAction: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(36.dp).background(DoableColors.Shared, CircleShape), contentAlignment = Alignment.Center) {
            Text(initial, color = Color.White, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f)) {
            Text(name, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = DoableColors.Muted)
        }
        if (action != null) TextButton(onClick = onAction, enabled = enabled) { Text(action) }
    }
}
