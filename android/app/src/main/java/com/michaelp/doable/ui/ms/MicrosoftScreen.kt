package com.michaelp.doable.ui.ms

import com.michaelp.doable.sync.MsList
import androidx.compose.ui.Alignment
import androidx.compose.material3.Switch
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.michaelp.doable.DoableApp
import com.michaelp.doable.net.CommandException
import com.michaelp.doable.ui.theme.DoableColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** What doable/ms/status says, for this screen. */
data class MsStatus(
    val configured: Boolean,
    val linked: Boolean,
    val account: String?,
    val lastSync: String?,
    val lastError: String?,
    val syncing: Boolean,
    val paused: Boolean = false,
    val code: String?,
    val verificationUri: String?,
    val codeError: String?,
) {
    companion object {
        fun parse(o: JsonObject): MsStatus {
            fun s(obj: JsonObject?, key: String) = obj?.get(key)?.jsonPrimitive?.contentOrNull
            fun b(key: String) = o[key]?.jsonPrimitive?.booleanOrNull == true
            val pending = o["pending"]?.jsonObject
            return MsStatus(
                configured = b("configured"),
                linked = b("linked"),
                account = s(o, "account"),
                lastSync = s(o, "last_sync"),
                lastError = s(o, "last_error"),
                syncing = b("syncing"),
                paused = b("paused"),
                code = s(pending, "user_code"),
                verificationUri = s(pending, "verification_uri"),
                codeError = s(pending, "error"),
            )
        }
    }
}

/** Link your Microsoft account so your To Do lists stay in step with Do-able until you switch over. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MicrosoftScreen(app: DoableApp, back: () -> Unit) {
    val sync = app.container.sync
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<MsStatus?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var refreshes by remember { mutableIntStateOf(0) }
    var confirmUnlink by remember { mutableStateOf(false) }

    var lists by remember { mutableStateOf<List<MsList>>(emptyList()) }
    var confirmRemove by remember { mutableStateOf<MsList?>(null) }
    var switching by remember { mutableStateOf(false) }

    suspend fun load() {
        status = runCatching { MsStatus.parse(sync.microsoft("status")) }
            .onFailure { error = "Connect to Home Assistant to see Microsoft To Do sync." }
            .onSuccess { error = null }
            .getOrNull() ?: status
        if (status?.linked == true) runCatching { sync.msLists() }.onSuccess { lists = it }
    }

    /** convert keeps the Do-able list (and its sharing) and only stops syncing it. */
    fun switchList(list: MsList, enabled: Boolean, convert: Boolean = false) {
        if (switching) return
        switching = true
        lists = lists.map { if (it == list) it.copy(synced = enabled) else it }
        scope.launch {
            try {
                if (convert && list.listId != null) sync.setMsListSync(list.listId, null, false)
                else sync.setMsListSync(null, list.remoteId, enabled)
            } catch (e: CommandException) {
                error = if (e.code == "busy") "Wait for the last list change to finish." else e.message
            } catch (e: Exception) {
                error = "Couldn't change “${list.name}”. Connect to Home Assistant and try again."
            }
            switching = false
            refreshes++ // reload, and keep the switches locked while the list is brought in
        }
    }

    fun run(command: String, args: Map<String, JsonElement> = emptyMap(), after: (JsonObject) -> Unit = {}) {
        scope.launch {
            busy = true
            try {
                after(sync.microsoft(command, args))
            } catch (e: CommandException) {
                error = e.message
            } catch (e: Exception) {
                error = "Connect to Home Assistant and try again."
            }
            load()
            busy = false
        }
    }

    // Poll while a code is waiting or a round is running.
    LaunchedEffect(refreshes) {
        load()
        while (true) {
            val s = status
            if (s == null || !(s.code != null || s.syncing)) break
            delay(3_000)
            load()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Microsoft To Do") },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                "While you still use Microsoft To Do, Home Assistant keeps your own lists in step both ways " +
                    "every few minutes. Lists others share with you sync through their owner. My Day, groups " +
                    "and colours stay in Do-able only.",
                color = DoableColors.Muted,
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val s = status
            when {
                s == null -> Unit
                !s.configured -> Text(
                    "Not set up yet. In Home Assistant, go to Settings > Devices & services > Do-able > Configure " +
                        "and enter the Application (client) ID of your Microsoft app registration.",
                )
                s.code != null -> CodeCard(s, context)
                !s.linked -> Button(onClick = { run("link") { refreshes++ } }, enabled = !busy) { Text("Link Microsoft account") }
                else -> {
                    Text("Linked to ${s.account?.takeIf { it.isNotBlank() } ?: "your Microsoft account"}", fontWeight = FontWeight.SemiBold)
                    Text(
                        when {
                            s.paused -> "Sync is paused. Nothing changes on either side until you resume." +
                                (s.lastSync?.let { " Last synced ${formatTime(it)}." } ?: "")
                            s.syncing -> "Syncing now…"
                            s.lastSync != null -> "Last synced ${formatTime(s.lastSync)}"
                            else -> "Not synced yet"
                        },
                        color = DoableColors.Muted,
                    )
                    s.lastError?.let { err ->
                        Text(
                            if (err == "sign_in_again") "Microsoft needs you to sign in again." else "Last sync failed: $err",
                            color = MaterialTheme.colorScheme.error,
                        )
                        if (err == "sign_in_again") {
                            Button(onClick = { run("link") { refreshes++ } }, enabled = !busy) { Text("Sign in again") }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (s.paused) {
                            Button(onClick = { run("pause", mapOf("paused" to JsonPrimitive(false))) { refreshes++ } }, enabled = !busy) {
                                Text("Resume sync")
                            }
                        } else {
                            Button(onClick = { run("sync") { refreshes++ } }, enabled = !busy && !s.syncing) { Text("Sync now") }
                            OutlinedButton(onClick = { run("pause", mapOf("paused" to JsonPrimitive(true))) { refreshes++ } }, enabled = !busy) {
                                Text("Pause sync")
                            }
                        }
                    }
                    TextButton(onClick = { confirmUnlink = true }, enabled = !busy) { Text("Unlink", color = MaterialTheme.colorScheme.error) }
                    if (lists.isNotEmpty()) {
                        Text("Lists", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Your Microsoft To Do lists. Switch one off to remove or convert it. Switch it on to sync it again.",
                            color = DoableColors.Muted,
                        )
                        lists.forEach { l ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text((l.icon?.let { "$it " } ?: "") + l.name)
                                }
                                Switch(
                                    checked = l.synced,
                                    onCheckedChange = { on -> if (on) switchList(l, true) else confirmRemove = l },
                                    enabled = !s.paused && !switching && !s.syncing,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    confirmRemove?.let { l ->
        val name = (l.icon?.let { "$it " } ?: "") + l.name
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Stop syncing “$name”?") },
            text = {
                Text(
                    if (l.inbox) "Convert keeps Tasks in Do-able without syncing.\n\nTo Do keeps its copy."
                    else "Remove deletes it from Do-able, for everyone it's shared with.\n\n" +
                        "Convert keeps it in Do-able, with its sharing, without syncing.\n\nTo Do keeps its copy either way.",
                )
            },
            confirmButton = {
                Row {
                    TextButton(onClick = { confirmRemove = null }) { Text("Cancel") }
                    TextButton(onClick = { confirmRemove = null; switchList(l, false, convert = true) }) { Text("Convert") }
                    if (!l.inbox) {
                        TextButton(onClick = { confirmRemove = null; switchList(l, false) }) {
                            Text("Remove", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            },
        )
    }

    if (confirmUnlink) {
        AlertDialog(
            onDismissRequest = { confirmUnlink = false },
            title = { Text("Unlink Microsoft To Do?") },
            text = { Text("Syncing stops. Your lists and tasks stay in both Do-able and Microsoft To Do.") },
            confirmButton = { TextButton(onClick = { confirmUnlink = false; run("unlink") }) { Text("Unlink") } },
            dismissButton = { TextButton(onClick = { confirmUnlink = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CodeCard(s: MsStatus, context: Context) {
    Surface(shape = RoundedCornerShape(12.dp), tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("1. Copy this code", fontWeight = FontWeight.SemiBold)
            Text(s.code ?: "", style = MaterialTheme.typography.headlineMedium, fontFamily = FontFamily.Monospace)
            Text("2. Sign in to Microsoft and enter it. This page updates by itself when you are done.", fontWeight = FontWeight.SemiBold)
            Button(onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Microsoft code", s.code))
                val uri = s.verificationUri ?: "https://microsoft.com/devicelogin"
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
            }) { Text("Copy code and open Microsoft") }
            s.codeError?.let { Text("Linking failed ($it). Go back and try again.", color = MaterialTheme.colorScheme.error) }
        }
    }
}

private fun formatTime(iso: String): String = runCatching {
    OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))
}.getOrDefault(iso)
