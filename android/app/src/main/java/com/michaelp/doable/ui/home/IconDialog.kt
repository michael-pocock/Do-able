package com.michaelp.doable.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.BreakIterator

/** Emoji offered for lists; any other emoji can be typed. */
val LIST_ICONS = listOf(
    "🛒", "🍔", "🍲", "🥕", "🍎", "🧁", "☕", "🍷",
    "🏠", "🧹", "🧺", "🛠️", "🌱", "🐔", "🐶", "🐱",
    "🎄", "🎁", "🎉", "✈️", "🏖️", "🚗", "⛺", "🎒",
    "💼", "💰", "📚", "🎓", "💊", "🏃", "⚽", "🎮",
    "✔️", "⭐", "❤️", "📌", "📅", "💡", "🔧", "📦",
)

/** The first visible character of what was typed, so "🎄🎄" or "🎄 tree" becomes "🎄". */
fun firstGrapheme(text: String): String? {
    val t = text.trim()
    if (t.isEmpty()) return null
    val it = BreakIterator.getCharacterInstance()
    it.setText(t)
    val end = it.next()
    return t.substring(0, if (end == BreakIterator.DONE) t.length else end)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IconDialog(current: String?, onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    var typed by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("List icon") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LIST_ICONS.forEach { emoji ->
                        Box(
                            Modifier.size(44.dp).clickable { onPick(emoji) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(emoji, style = MaterialTheme.typography.headlineSmall)
                        }
                    }
                }
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it.take(16) },
                    label = { Text("Or type any emoji") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = firstGrapheme(typed) != null, onClick = { onPick(firstGrapheme(typed)) }) { Text("Use") }
        },
        dismissButton = {
            Row2 {
                if (current != null) TextButton(onClick = { onPick(null) }) { Text("No icon") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun Row2(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.Row { content() }
}
