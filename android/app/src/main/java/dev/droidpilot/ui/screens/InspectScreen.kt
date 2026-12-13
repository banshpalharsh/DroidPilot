package dev.droidpilot.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.a11y.PilotAccessibilityService
import dev.droidpilot.a11y.UiTree
import dev.droidpilot.ui.UiActions
import dev.droidpilot.ui.timeOf
import dev.droidpilot.ui.theme.CodeStyle
import dev.droidpilot.ui.theme.Palette

@Composable
fun InspectScreen(modifier: Modifier, actions: UiActions) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Column(modifier.fillMaxSize()) {
        Text("Inspect", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 8.dp))
        TabRow(selectedTabIndex = tab) {
            listOf("Console", "Network", "UI tree").forEachIndexed { i, t ->
                Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) })
            }
        }
        when (tab) {
            0 -> ConsolePane(actions)
            1 -> NetworkPane(actions)
            else -> TreePane(actions)
        }
    }
}

@Composable
private fun EmptyBrowser(actions: UiActions) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("These panels show the DroidPilot browser's active tab only. Chrome and other apps cannot be inspected.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Button(onClick = actions.openBrowser) { Text("Open browser") }
    }
}

@Composable
private fun ConsolePane(actions: UiActions) {
    val engine = DroidPilotApp.instance.browser
    val rev by engine.revision.collectAsState()
    val tabs by engine.tabsInfo.collectAsState()
    var level by rememberSaveable { mutableStateOf("all") }
    if (tabs.isEmpty()) { EmptyBrowser(actions); return }
    val entries = remember(rev, level) { engine.console().filter { level == "all" || it.level == level }.reversed() }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        listOf("all", "error", "warning", "log", "debug").forEach { l -> FilterChip(level == l, { level = l }, label = { Text(l) }) }
        TextButton(onClick = { engine.clearConsole() }) { Text("Clear") }
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        items(entries) { e ->
            val c = when (e.level) { "error" -> Palette.Danger; "warning" -> Palette.Warn; "debug" -> Palette.Muted; else -> MaterialTheme.colorScheme.onSurface }
            Column(Modifier.padding(vertical = 6.dp)) {
                SelectionContainer { Text(e.message, style = CodeStyle, color = c) }
                Text("${timeOf(e.ts)} · ${e.source?.substringAfterLast('/')?.take(60) ?: ""}:${e.line}", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        }
    }
}

@Composable
private fun NetworkPane(actions: UiActions) {
    val engine = DroidPilotApp.instance.browser
    val rev by engine.revision.collectAsState()
    val tabs by engine.tabsInfo.collectAsState()
    var filter by rememberSaveable { mutableStateOf("") }
    if (tabs.isEmpty()) { EmptyBrowser(actions); return }
    val entries = remember(rev, filter) { engine.network().filter { filter.isBlank() || it.url.contains(filter, true) }.reversed() }
    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(filter, { filter = it }, singleLine = true, label = { Text("Filter URL") }, modifier = Modifier.weight(1f))
        TextButton(onClick = { engine.clearNetwork() }) { Text("Clear") }
    }
    Text("Observed via WebViewClient.shouldInterceptRequest. Status is shown for HTTP errors; full status/timing come from browser_network_requests.",
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp))
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        items(entries) { n ->
            Row(Modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(n.method, style = CodeStyle, color = Palette.Info, modifier = Modifier.width(52.dp))
                Text(n.status?.toString() ?: if (n.error != null) "ERR" else "·", style = CodeStyle,
                    color = if ((n.status ?: 0) >= 400 || n.error != null) Palette.Danger else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(40.dp))
                Column(Modifier.weight(1f)) {
                    Text(n.url, style = CodeStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (n.error != null) Text(n.error!!, style = MaterialTheme.typography.labelSmall, color = Palette.Danger)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        }
    }
}

@Composable
private fun TreePane(actions: UiActions) {
    val a11y by PilotAccessibilityService.connected.collectAsState()
    var dump by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        if (!a11y) {
            Text("Enable the DroidPilot accessibility service to inspect other apps.", color = Palette.Warn, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            Button(onClick = actions.openAccessibilitySettings) { Text("Open accessibility settings") }
        } else {
            Text("Captures the accessibility tree of all visible windows (this includes DroidPilot itself while you are on this screen).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                val svc = PilotAccessibilityService.instance
                dump = if (svc == null) "service not connected" else UiTree.render(UiTree.snapshot(svc), interactiveOnly = false)
            }) { Text("Capture tree") }
            Spacer(Modifier.height(8.dp))
            SelectionContainer(Modifier.fillMaxWidth().weight(1f)) {
                Text(dump, style = CodeStyle, modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
                    .verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(8.dp))
            }
        }
    }
}
