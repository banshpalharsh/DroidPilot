package dev.droidpilot.ui.screens

import dev.droidpilot.core.sys
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.core.LogLevel
import dev.droidpilot.ui.EventRow
import dev.droidpilot.ui.timeOf

@Composable
fun LogScreen(modifier: Modifier) {
    val log = DroidPilotApp.instance.log
    val events by log.events.collectAsState()
    var level by rememberSaveable { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    val shown = events.filter { level == null || it.level.name == level }
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 16.dp, 8.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Activity log", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                val text = shown.joinToString("\n") { "${timeOf(it.ts)}\t${it.level}\t${it.title}\t${it.detail}" }
                ctx.sys<ClipboardManager>().setPrimaryClip(ClipData.newPlainText("DroidPilot log", text))
                Toast.makeText(ctx, "Copied ${shown.size} events", Toast.LENGTH_SHORT).show()
            }) { Text("Copy") }
            TextButton(onClick = { log.clear() }) { Text("Clear") }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(level == null, { level = null }, label = { Text("All") })
            LogLevel.entries.forEach { l -> FilterChip(level == l.name, { level = l.name }, label = { Text(l.name.lowercase()) }) }
        }
        Text("Every remote command, approval, denial and security event is recorded here and in app-private storage (audit.log).",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp, 8.dp))
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            items(shown) { e -> EventRow(e); HorizontalDivider(color = MaterialTheme.colorScheme.outline) }
        }
    }
}
