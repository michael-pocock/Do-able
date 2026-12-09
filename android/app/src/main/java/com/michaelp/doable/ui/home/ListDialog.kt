package com.michaelp.doable.ui.home

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddReaction
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.michaelp.doable.ui.theme.DoableColors
import java.text.BreakIterator
import com.michaelp.doable.data.GroupEntity
import com.michaelp.doable.data.ListKinds

/** Emoji offered for lists; any other emoji can be typed at the start of the title. */
val LIST_ICONS = listOf(
    "🛒", "🍔", "🍲", "🥕", "🍎", "🧁", "☕", "🍷",
    "🏠", "🧹", "🧺", "🛠️", "🌱", "🐔", "🐶", "🐱",
    "🎄", "🎁", "🎉", "✈️", "🏖️", "🚗", "⛺", "🎒",
    "💼", "💰", "📚", "🎓", "💊", "🏃", "⚽", "🎮",
    "✔️", "⭐", "❤️", "📌", "📅", "💡", "🔧", "📦",
)

/** List colours, stored by name on the server (the list's `color`). */
val LIST_COLORS = listOf(
    "darkblue" to Color(0xFF1F5FBF),
    "blue" to Color(0xFF6F82D6),
    "purple" to Color(0xFFB273B8),
    "pink" to Color(0xFFDB6A8C),
    "red" to Color(0xFFDB6158),
    "green" to Color(0xFF3F9467),
    "teal" to Color(0xFF3A938D),
    "grey" to Color(0xFF7F8C96),
)

fun listColor(name: String?): Color? = LIST_COLORS.firstOrNull { it.first == name }?.second

/** The first visible character of what was typed, so "🎄🎄" or "🎄 tree" becomes "🎄". */
fun firstGrapheme(text: String): String? {
    val t = text.trim()
    if (t.isEmpty()) return null
    val it = BreakIterator.getCharacterInstance()
    it.setText(t)
    val end = it.next()
    return t.substring(0, if (end == BreakIterator.DONE) t.length else end)
}

/** True when the character is a pictograph (an emoji) rather than a letter, digit or punctuation. */
fun isEmoji(grapheme: String): Boolean {
    val cp = grapheme.codePointAt(0)
    return cp >= 0x1F000 || cp in 0x2190..0x2BFF || cp in 0x3030..0x303D || cp == 0x00A9 || cp == 0x00AE ||
        Character.getType(cp) == Character.OTHER_SYMBOL.toInt()
}

/** "🛒 Groceries" typed with the keyboard becomes icon 🛒 and name "Groceries". */
fun splitLeadingEmoji(text: String): Pair<String?, String> {
    val first = firstGrapheme(text) ?: return null to ""
    if (!isEmoji(first)) return null to text.trim()
    return first to text.trim().removePrefix(first).trim()
}

/**
 * New list and Rename list: the title, an emoji (from the grid, or typed at the start of
 * the title with the keyboard) and a colour, in one dialog.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ListDialog(
    title: String,
    confirmLabel: String,
    initialName: String = "",
    initialIcon: String? = null,
    initialColor: String? = null,
    /** Offer Tasks or Shopping (when creating a list). */
    showKind: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (name: String, icon: String?, color: String?, kind: String) -> Unit,
) {
    var kind by rememberSaveable { mutableStateOf(ListKinds.TASKS) }
    var name by rememberSaveable { mutableStateOf(initialName) }
    var icon by rememberSaveable { mutableStateOf(initialIcon) }
    var color by rememberSaveable { mutableStateOf(initialColor) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    // An emoji typed at the start of the title becomes the icon.
    val (typedIcon, typedName) = splitLeadingEmoji(name)
    val finalIcon = typedIcon ?: icon
    val finalName = if (typedIcon != null) typedName else name.trim()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { picking = !picking }) {
                        if (finalIcon != null) {
                            Text(finalIcon, style = MaterialTheme.typography.headlineSmall)
                        } else {
                            Icon(Icons.Filled.AddReaction, "Choose emoji", tint = listColor(color) ?: DoableColors.Accent)
                        }
                    }
                    TextField(
                        value = name,
                        onValueChange = { name = it.take(200) },
                        placeholder = { Text("Enter list title") },
                        singleLine = true,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                        ),
                        modifier = Modifier.weight(1f).focusRequester(focus),
                    )
                }
                if (showKind) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        listOf(ListKinds.TASKS to "Tasks", ListKinds.SHOPPING to "Shopping").forEach { (key, label) ->
                            Row(
                                Modifier.clickable { kind = key }.padding(end = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = kind == key, onClick = { kind = key })
                                Text(label)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (picking) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        LIST_ICONS.forEach { emoji ->
                            Box(
                                Modifier.size(44.dp).clickable {
                                    icon = emoji
                                    if (typedIcon != null) name = typedName
                                    picking = false
                                },
                                contentAlignment = Alignment.Center,
                            ) { Text(emoji, style = MaterialTheme.typography.headlineSmall) }
                        }
                    }
                    Text(
                        "Tip: you can also type an emoji at the start of the title.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DoableColors.Muted,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    if (finalIcon != null) {
                        TextButton(onClick = {
                            icon = null
                            if (typedIcon != null) name = typedName
                            picking = false
                        }) { Text("Remove emoji") }
                    }
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        NoColorDot(selected = color == null) { color = null }
                        LIST_COLORS.forEach { (key, value) ->
                            ColorDot(key, value, selected = color == key) { color = key }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = finalName.isNotBlank(), onClick = { onConfirm(finalName, finalIcon, color, kind) }) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The default, no list colour: an empty circle with a line through it. */
@Composable
private fun NoColorDot(selected: Boolean, onClick: () -> Unit) {
    val line = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        Modifier
            .size(36.dp)
            .border(2.dp, line, CircleShape)
            .drawBehind {
                if (!selected) {
                    val inset = size.width * 0.22f
                    drawLine(line, Offset(size.width - inset, inset), Offset(inset, size.height - inset), strokeWidth = 2.dp.toPx())
                }
            }
            .clickable(onClickLabel = "No colour", onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Icon(Icons.Filled.Check, "No colour, selected", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun ColorDot(key: String, color: Color, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(36.dp)
            .background(color, CircleShape)
            .clickable(onClickLabel = key, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Icon(Icons.Filled.Check, "Selected", tint = Color.White, modifier = Modifier.size(20.dp))
    }
}

/** Group picker shared by Home and the list menu. */
@Composable
fun GroupPickerDialog(
    groups: List<GroupEntity>,
    current: String?,
    onDismiss: () -> Unit,
    onNewGroup: (String) -> Unit,
    onPick: (String?) -> Unit,
) {
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        NameDialog("New group", "", onDismiss = onDismiss, onConfirm = onNewGroup)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move to group") },
        text = {
            Column {
                groups.forEach { g ->
                    Text(
                        g.name,
                        fontWeight = if (g.id == current) androidx.compose.ui.text.font.FontWeight.Bold else null,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable { onPick(g.id) }.padding(vertical = 12.dp),
                    )
                }
                if (current != null) {
                    Text("No group", modifier = Modifier.fillMaxWidth().clickable { onPick(null) }.padding(vertical = 12.dp))
                }
                Text(
                    "New group…",
                    color = DoableColors.Accent,
                    modifier = Modifier.fillMaxWidth().clickable { naming = true }.padding(vertical = 12.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
