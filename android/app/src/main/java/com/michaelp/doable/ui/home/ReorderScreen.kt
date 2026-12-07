package com.michaelp.doable.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.michaelp.doable.DoableApp
import com.michaelp.doable.data.Repository
import com.michaelp.doable.ui.theme.DoableColors

/** A row in the reorder screen. */
data class OrderRow(val id: String, val label: String, val icon: String?, val isGroup: Boolean)

/** Drag lists and groups into order. Lists move between groups from their long-press menu. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReorderScreen(app: DoableApp, back: () -> Unit) {
    val repo = app.container.repo
    val lists by remember { repo.lists() }.collectAsState(initial = null)
    val groups by remember { repo.groups() }.collectAsState(initial = null)
    val l = lists
    val g = groups

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Done") } },
                title = { Text("Reorder lists") },
            )
        },
    ) { padding ->
        if (l == null || g == null) return@Scaffold
        val entries = homeEntries(l, g)
        // Current positions, looked up when saving so a second drag starts from what was saved.
        val positions by rememberUpdatedState(
            l.associate { it.id to it.position } + g.associate { it.id to it.position },
        )
        val structure = entries.map { e ->
            when (e) {
                is HomeEntry.ListEntry -> e.list.id
                is HomeEntry.GroupEntry -> e.group.id + ":" + e.lists.joinToString(",") { it.id }
            }
        }.sorted().joinToString("|")

        val top = remember(structure) {
            mutableStateListOf<OrderRow>().apply {
                entries.forEach { e ->
                    add(
                        when (e) {
                            is HomeEntry.ListEntry -> OrderRow(e.list.id, e.list.name, e.list.icon, false)
                            is HomeEntry.GroupEntry -> OrderRow(e.group.id, e.group.name, null, true)
                        },
                    )
                }
            }
        }
        val inGroups = remember(structure) {
            entries.filterIsInstance<HomeEntry.GroupEntry>().associate { e ->
                e.group.id to mutableStateListOf<OrderRow>().apply {
                    e.lists.forEach { add(OrderRow(it.id, it.name, it.icon, false)) }
                }
            }
        }

        fun save(rows: List<OrderRow>) {
            val items = rows.map { Repository.OrderItem(it.id, it.isGroup, positions[it.id]) }
            app.launchIo { repo.reorder(items) }
        }

        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            Text(
                "Drag the handle, or use the arrows. To move a list into a group, hold it on the home screen and choose Move to group.",
                style = MaterialTheme.typography.bodySmall,
                color = DoableColors.Muted,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            DragColumn(top) { save(top) }
            entries.filterIsInstance<HomeEntry.GroupEntry>().forEach { e ->
                val rows = inGroups[e.group.id] ?: return@forEach
                if (rows.size > 1) {
                    Text(
                        "In ${e.group.name}",
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 20.dp, top = 20.dp, bottom = 4.dp),
                    )
                    DragColumn(rows) { save(rows) }
                }
            }
        }
    }
}

@Composable
private fun DragColumn(items: SnapshotStateList<OrderRow>, onDrop: () -> Unit) {
    val rowHeight = 56.dp
    val rowPx = with(LocalDensity.current) { rowHeight.toPx() }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    val drop by rememberUpdatedState(onDrop)

    fun move(from: Int, to: Int) {
        if (from == to || to !in items.indices) return
        items.add(to, items.removeAt(from))
    }

    Column {
        items.forEach { row ->
            key(row.id) {
                val dragging = row.id == draggingId
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(rowHeight)
                        .zIndex(if (dragging) 1f else 0f)
                        .graphicsLayer { translationY = if (dragging) offset else 0f }
                        .background(if (dragging) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface)
                        .padding(start = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Filled.DragHandle,
                        contentDescription = "Drag ${row.label}",
                        tint = DoableColors.Muted,
                        modifier = Modifier
                            .size(48.dp)
                            .padding(12.dp)
                            .pointerInput(row.id) {
                                detectDragGestures(
                                    onDragStart = { draggingId = row.id; offset = 0f },
                                    onDragEnd = { draggingId = null; offset = 0f; drop() },
                                    onDragCancel = { draggingId = null; offset = 0f; drop() },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        offset += amount.y
                                        val index = items.indexOfFirst { it.id == row.id }
                                        if (offset > rowPx / 2 && index < items.lastIndex) {
                                            move(index, index + 1)
                                            offset -= rowPx
                                        } else if (offset < -rowPx / 2 && index > 0) {
                                            move(index, index - 1)
                                            offset += rowPx
                                        }
                                    },
                                )
                            },
                    )
                    if (row.isGroup) {
                        Icon(Icons.Filled.Folder, null, tint = DoableColors.Muted)
                    } else {
                        ListIcon(row.icon, shared = false)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        row.label,
                        fontWeight = if (row.isGroup) FontWeight.SemiBold else null,
                        modifier = Modifier.weight(1f),
                    )
                    val index = items.indexOf(row)
                    IconButton(enabled = index > 0, onClick = { move(index, index - 1); drop() }) {
                        Icon(Icons.Filled.KeyboardArrowUp, "Move ${row.label} up")
                    }
                    IconButton(enabled = index < items.lastIndex, onClick = { move(index, index + 1); drop() }) {
                        Icon(Icons.Filled.KeyboardArrowDown, "Move ${row.label} down")
                    }
                }
            }
        }
    }
}
