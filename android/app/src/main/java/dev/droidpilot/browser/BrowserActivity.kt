package dev.droidpilot.browser

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.ui.Pill
import dev.droidpilot.ui.theme.DroidPilotTheme
import dev.droidpilot.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** On-screen host for BrowserEngine's tabs. Closing it returns the tabs to headless mode; they keep running. */
class BrowserActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = DroidPilotApp.instance
        setContent {
            val s by app.settings.state.collectAsState()
            DroidPilotTheme(dark = s.darkTheme) { BrowserUi(this) }
        }
        app.appScope.launch { app.browser.ensureTab() }
    }

    override fun onDestroy() {
        DroidPilotApp.instance.browser.detachHost()
        super.onDestroy()
    }
}

private enum class Sheet { NONE, TABS, HISTORY, BOOKMARKS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowserUi(activity: BrowserActivity) {
    val app = DroidPilotApp.instance
    val engine = app.browser
    val tabs by engine.tabsInfo.collectAsState()
    val activeId by engine.activeId.collectAsState()
    val settings by app.settings.state.collectAsState()
    val remoteAt by engine.remoteActiveAt.collectAsState()
    val history by engine.history.collectAsState()
    val bookmarks by engine.bookmarks.collectAsState()
    val scope = rememberCoroutineScope()
    val active = tabs.firstOrNull { it.id == activeId }
    var input by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf(Sheet.NONE) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    LaunchedEffect(active?.url, editing) { if (!editing) input = active?.url.orEmpty() }

    BackHandler {
        scope.launch { if (!engine.goBack()) activity.finish() }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding().imePadding()) {
        // Security indicators: JS / devtools / remote control are always visible.
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (now - remoteAt < 10_000) Pill("CLAUDE CONTROLLING", Palette.Accent)
            if (settings.browserJavascript) { Text(" "); Pill("JS ON", Palette.Warn) }
            if (settings.erudaAutoInject && settings.browserJavascript) { Text(" "); Pill("DEVTOOLS", Palette.Info) }
            if (settings.desktopUserAgent) { Text(" "); Pill("DESKTOP UA", Palette.Muted) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { scope.launch { engine.goBack() } }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            IconButton(onClick = { scope.launch { engine.goForward() } }) { Icon(Icons.AutoMirrored.Filled.ArrowForward, "Forward") }
            OutlinedTextField(
                value = input,
                onValueChange = { input = it; editing = true },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = {
                    editing = false
                    scope.launch { engine.loadInUi(input) }
                }),
            )
            IconButton(onClick = { scope.launch { engine.reload(30_000) } }) { Icon(Icons.Filled.Refresh, "Reload") }
            TextButton(onClick = { sheet = Sheet.TABS }) { Text("${tabs.size}") }
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Menu") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("New tab") }, onClick = { menu = false; scope.launch { engine.newTab(null) } })
                DropdownMenuItem(text = { Text("Bookmark this page") }, onClick = {
                    menu = false; active?.let { engine.addBookmark(it.url, it.title) }
                })
                DropdownMenuItem(text = { Text("Bookmarks") }, onClick = { menu = false; sheet = Sheet.BOOKMARKS })
                DropdownMenuItem(text = { Text("History") }, onClick = { menu = false; sheet = Sheet.HISTORY })
                DropdownMenuItem(text = { Text("Show Eruda console") }, onClick = {
                    menu = false
                    scope.launch { runCatching { engine.ensureEruda(); engine.evalString("(function(){eruda.show('console');return 'ok'})()") } }
                })
                DropdownMenuItem(text = { Text(if (settings.desktopUserAgent) "Mobile site" else "Desktop site") }, onClick = {
                    menu = false
                    app.settings.update { it.copy(desktopUserAgent = !it.desktopUserAgent) }
                    scope.launch { engine.applySettings(); engine.reload(30_000) }
                })
                DropdownMenuItem(text = { Text(if (settings.browserJavascript) "Disable JavaScript" else "Enable JavaScript") }, onClick = {
                    menu = false
                    app.settings.update { it.copy(browserJavascript = !it.browserJavascript) }
                    scope.launch { engine.applySettings(); engine.reload(30_000) }
                })
            }
        }
        val loading = active?.loading == true
        val progress = (active?.progress ?: 0) / 100f
        if (loading) LinearProgressIndicator(progress = { progress.coerceIn(0.05f, 1f) }, modifier = Modifier.fillMaxWidth())
        AndroidView(factory = { ctx -> engine.attachHost(ctx) }, modifier = Modifier.fillMaxWidth().weight(1f))
    }

    if (sheet != Sheet.NONE) {
        ModalBottomSheet(onDismissRequest = { sheet = Sheet.NONE }) {
            when (sheet) {
                Sheet.TABS -> SheetList("Tabs", tabs.map { Triple(it.id.toString(), it.title.ifBlank { "New tab" }, it.url) },
                    onPick = { id -> sheet = Sheet.NONE; scope.launch { engine.switchTo(id.toInt()) } },
                    onRemove = { id -> scope.launch { engine.closeTab(id.toInt()) } },
                    footer = { TextButton(onClick = { sheet = Sheet.NONE; scope.launch { engine.newTab(null) } }) { Text("New tab") } })
                Sheet.HISTORY -> SheetList("History", history.map { Triple(it.url, it.title.ifBlank { it.url }, it.url) },
                    onPick = { url -> sheet = Sheet.NONE; scope.launch { engine.loadInUi(url) } }, onRemove = null, footer = {})
                Sheet.BOOKMARKS -> SheetList("Bookmarks", bookmarks.map { Triple(it.url, it.title.ifBlank { it.url }, it.url) },
                    onPick = { url -> sheet = Sheet.NONE; scope.launch { engine.loadInUi(url) } }, onRemove = { engine.removeBookmark(it) }, footer = {})
                Sheet.NONE -> Unit
            }
        }
    }
}

@Composable
private fun SheetList(title: String, rows: List<Triple<String, String, String>>, onPick: (String) -> Unit, onRemove: ((String) -> Unit)?, footer: @Composable () -> Unit) {
    Column(Modifier.padding(16.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (rows.isEmpty()) Text("Empty", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
        LazyColumn {
            items(rows) { (key, label, sub) ->
                Row(Modifier.fillMaxWidth().clickable { onPick(key) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (onRemove != null) TextButton(onClick = { onRemove(key) }) { Text("✕") }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            }
        }
        footer()
    }
}
