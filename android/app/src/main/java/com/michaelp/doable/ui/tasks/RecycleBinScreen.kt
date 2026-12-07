package com.michaelp.doable.ui.tasks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.michaelp.doable.DoableApp
import com.michaelp.doable.data.Repository
import com.michaelp.doable.sync.DeletedTask
import com.michaelp.doable.sync.Person
import com.michaelp.doable.ui.theme.DoableColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** A list's deleted tasks, from the server, each with a Restore button. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecycleBinScreen(app: DoableApp, listId: String, back: () -> Unit) {
    val repo = app.container.repo
    val sync = app.container.sync
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var tasks by remember { mutableStateOf<List<DeletedTask>?>(null) }
    var people by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var me by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var listName by remember { mutableStateOf("") }

    LaunchedEffect(listId) {
        withContext(Dispatchers.IO) {
            listName = repo.dao.list(listId)?.name ?: ""
            me = repo.dao.meta(Repository.META_USER_ID)
            people = Person.parse(repo.dao.meta(Repository.META_USERS)).associate { it.id to it.name }
            runCatching { sync.deletedTasks(listId) }
                .onSuccess { tasks = it; error = null }
                .onFailure { error = "Connect to Home Assistant to see deleted tasks." }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (listName.isEmpty()) "Recycle bin" else "Recycle bin · $listName", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            val list = tasks
            when {
                error != null -> Text(error!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(20.dp))
                list == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                list.isEmpty() -> Text("Nothing deleted in this list.", color = DoableColors.Muted, modifier = Modifier.padding(20.dp))
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(list, key = { it.task.id }) { d ->
                        Row(
                            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    d.task.title,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    textDecoration = if (d.task.done) TextDecoration.LineThrough else null,
                                )
                                binDetail(d, people, me)?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = DoableColors.Muted)
                                }
                            }
                            TextButton(onClick = {
                                tasks = list - d
                                app.launchIo { repo.restoreFromBin(d.task) }
                                scope.launch { snackbar.showSnackbar("“${d.task.title}” is back in the list.") }
                            }) { Text("Restore") }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

/** "Completed · 2 steps · Deleted 7 Dec 14:05 by Ben" (the parts that are known). */
internal fun binDetail(d: DeletedTask, people: Map<String, String>, me: String?): String? {
    val parts = buildList {
        if (d.task.done) add("Completed")
        if (d.stepsTotal > 0) add(if (d.stepsTotal == 1) "1 step" else "${d.stepsTotal} steps")
        d.deletedAt?.let { at ->
            val time = runCatching {
                OffsetDateTime.parse(at).atZoneSameInstant(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))
            }.getOrNull()
            val who = when (d.deletedBy) {
                null -> null
                me -> "you"
                else -> people[d.deletedBy]?.takeIf { it.isNotBlank() }
            }
            add(listOfNotNull("Deleted", time, who?.let { "by $it" }).joinToString(" "))
        }
    }
    return parts.joinToString(" · ").ifEmpty { null }
}
