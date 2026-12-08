package com.michaelp.doable.update

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.michaelp.doable.DoableApp

/** "Update available" on Home: nothing at all while the app is up to date. */
@Composable
fun UpdateBanner(app: DoableApp) {
    val updater = app.container.updater
    val state by updater.state.collectAsState()
    val (title, detail, release) = when (val s = state) {
        AppUpdater.State.Idle -> return
        is AppUpdater.State.Available -> Triple("Do-able ${s.release.version} is available", "You have ${updater.currentVersion}.", s.release)
        is AppUpdater.State.Downloading -> Triple("Downloading Do-able ${s.release.version}", "${s.percent}%", null)
        is AppUpdater.State.Installing -> Triple("Installing Do-able ${s.release.version}", "Android may ask you to confirm.", null)
        is AppUpdater.State.Failed -> Triple(s.message, null, s.release)
    }
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.SemiBold)
                    detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                if (release != null) {
                    TextButton(onClick = { app.launchIo { updater.install(release) } }) { Text("Update") }
                }
            }
            (state as? AppUpdater.State.Downloading)?.let {
                LinearProgressIndicator(progress = { it.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp))
            }
        }
    }
}
