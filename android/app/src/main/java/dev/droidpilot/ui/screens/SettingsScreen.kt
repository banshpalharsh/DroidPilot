package dev.droidpilot.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.droidpilot.BuildConfig
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.a11y.PilotAccessibilityService
import dev.droidpilot.agent.Category
import dev.droidpilot.agent.Decision
import dev.droidpilot.capture.ScreenCaptureService
import dev.droidpilot.core.SettingsSnapshot
import dev.droidpilot.ui.SectionCard
import dev.droidpilot.ui.StatusRow
import dev.droidpilot.ui.UiActions
import dev.droidpilot.ui.theme.Palette
import kotlinx.coroutines.launch

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onChange)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(modifier: Modifier, actions: UiActions) {
    val app = DroidPilotApp.instance
    val s by app.settings.state.collectAsState()
    val a11y by PilotAccessibilityService.connected.collectAsState()
    val mp by ScreenCaptureService.active.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var resumeTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumeTick++ }
    val notif = remember(resumeTick) { actions.isNotificationGranted() }
    val battery = remember(resumeTick) { actions.isBatteryExempt() }
    fun set(block: (SettingsSnapshot) -> SettingsSnapshot) = app.settings.update(block)

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Permissions & security", style = MaterialTheme.typography.headlineSmall)

        SectionCard("Android permissions") {
            StatusRow("Accessibility service", if (a11y) "enabled" else "tap to enable", if (a11y) Palette.Ok else Palette.Danger, actions.openAccessibilitySettings)
            StatusRow("Notifications", if (notif) "granted" else "tap to grant", if (notif) Palette.Ok else Palette.Warn, actions.requestNotifications)
            StatusRow("Battery optimisation", if (battery) "unrestricted" else "tap to exempt", if (battery) Palette.Ok else Palette.Warn, actions.requestBatteryExemption)
            Text("Samsung One UI: also add DroidPilot to Settings → Battery → Background usage limits → Never sleeping apps.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionCard("Screen capture") {
            ToggleRow("Allow screen capture", "Claude may request screenshots. FLAG_SECURE apps stay blank.", s.allowScreenCapture) { v -> set { it.copy(allowScreenCapture = v) } }
            StatusRow("Method", when { mp -> "MediaProjection session active"; a11y -> "Accessibility screenshot (Android 11+)"; else -> "unavailable" },
                if (mp || a11y) Palette.Ok else Palette.Muted)
            Spacer(Modifier.height(6.dp))
            if (mp) OutlinedButton(onClick = { ScreenCaptureService.stop(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Stop MediaProjection session") }
            else OutlinedButton(onClick = actions.requestMediaProjection, modifier = Modifier.fillMaxWidth()) { Text("Start MediaProjection session (optional)") }
        }

        SectionCard("Action policy") {
            Text("What Claude may do without asking. Destructive actions always need approval or are blocked.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Category.entries.forEach { c ->
                Spacer(Modifier.height(10.dp))
                Text(when (c) {
                    Category.READ -> "Read · inspect screen, UI tree, page, files"
                    Category.NORMAL -> "Interact · tap, type, scroll, navigate, run page JS"
                    Category.SENSITIVE -> "Sensitive · send/pay/install labels, passwords, overwrite"
                    Category.DESTRUCTIVE -> "Destructive · delete"
                }, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                val options = if (c == Category.DESTRUCTIVE) listOf(Decision.ASK, Decision.DENY) else Decision.entries
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    options.forEachIndexed { i, d ->
                        SegmentedButton(
                            selected = s.policies[c] == d,
                            onClick = { set { it.copy(policies = it.policies + (c to d)) } },
                            shape = SegmentedButtonDefaults.itemShape(i, options.size),
                        ) { Text(d.name.lowercase().replaceFirstChar { ch -> ch.uppercase() }) }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("Approval timeout: ${s.confirmTimeoutSec}s", style = MaterialTheme.typography.bodyMedium)
            Slider(value = s.confirmTimeoutSec.toFloat(), onValueChange = { v -> set { it.copy(confirmTimeoutSec = v.toInt()) } }, valueRange = 15f..120f, steps = 6)
            ToggleRow("Pause agent", "Stay connected but refuse every command", s.agentPaused) { v -> set { it.copy(agentPaused = v) } }
        }

        SectionCard("Files Claude may access") {
            if (s.fileRoots.isEmpty()) Text("None. Claude cannot read or write any file.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            s.fileRoots.forEach { r ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(r.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        runCatching { ctx.contentResolver.releasePersistableUriPermission(r.uri,
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
                        set { it.copy(fileRoots = it.fileRoots.filterNot { f -> f.name == r.name }) }
                        app.log.security("Folder access removed", r.name)
                    }) { Text("Remove", color = Palette.Danger) }
                }
            }
            OutlinedButton(onClick = actions.pickFolder, modifier = Modifier.fillMaxWidth()) { Text("Authorise a folder…") }
        }

        SectionCard("Browser") {
            ToggleRow("JavaScript", "Required for page inspection, eval and Eruda", s.browserJavascript) { v ->
                set { it.copy(browserJavascript = v) }; scope.launch { app.browser.applySettings() }
            }
            ToggleRow("Inject Eruda automatically", "Shows the Eruda devtools button on pages opened on screen", s.erudaAutoInject) { v -> set { it.copy(erudaAutoInject = v) } }
            ToggleRow("Desktop user agent", "Request desktop versions of sites", s.desktopUserAgent) { v ->
                set { it.copy(desktopUserAgent = v) }; scope.launch { app.browser.applySettings() }
            }
            TextButton(onClick = { scope.launch { app.browser.clearData(true, true, true, true); app.log.security("Browser data cleared by owner") } }) {
                Text("Clear browser data", color = Palette.Danger)
            }
        }

        SectionCard("Agent") {
            ToggleRow("Start on boot", "Reconnect after a restart (Android may still delay it)", s.autoStartOnBoot) { v -> set { it.copy(autoStartOnBoot = v) } }
            Text("Theme", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(6.dp))
            val themes = listOf<Pair<String, Boolean?>>("System" to null, "Dark" to true, "Light" to false)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                themes.forEachIndexed { i, (label, v) ->
                    SegmentedButton(selected = s.darkTheme == v, onClick = { set { it.copy(darkTheme = v) } },
                        shape = SegmentedButtonDefaults.itemShape(i, themes.size)) { Text(label) }
                }
            }
        }

        SectionCard("About") {
            Text("DroidPilot ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
            Text("Includes Eruda 3.4.3 (MIT, liriliri) unmodified, and patterns adapted from AndroidAgentBridge (MIT, Pluginslab). " +
                "DroidPilot never stores Claude credentials; it only holds a relay device credential in the Android Keystore.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
