package dev.droidpilot.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.a11y.PilotAccessibilityService
import dev.droidpilot.agent.AgentService
import dev.droidpilot.capture.ScreenCaptureService
import dev.droidpilot.relay.RelayState
import dev.droidpilot.ui.EventRow
import dev.droidpilot.ui.Pill
import dev.droidpilot.ui.SectionCard
import dev.droidpilot.ui.StatusRow
import dev.droidpilot.ui.Tab
import dev.droidpilot.ui.UiActions
import dev.droidpilot.ui.ago
import dev.droidpilot.ui.theme.Palette
import kotlinx.coroutines.delay

@Composable
fun DashboardScreen(modifier: Modifier, actions: UiActions, navigate: (Tab) -> Unit) {
    val app = DroidPilotApp.instance
    val ctx = LocalContext.current
    val running by AgentService.running.collectAsState()
    val relay by app.relay.status.collectAsState()
    val a11y by PilotAccessibilityService.connected.collectAsState()
    val mp by ScreenCaptureService.active.collectAsState()
    val settings by app.settings.state.collectAsState()
    val last by app.executor.lastTask.collectAsState()
    val events by app.log.events.collectAsState()
    val pending by app.confirmations.pending.collectAsState()
    val tabs by app.browser.tabsInfo.collectAsState()
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { delay(5_000); tick++ } }
    val refreshTick = tick // reading the state recomposes relative timestamps every 5s

    val (stateText, stateColor) = when {
        !running -> "Agent stopped" to Palette.Muted
        settings.agentPaused -> "Paused" to Palette.Warn
        relay.state == RelayState.CONNECTED -> "Online · ready for Claude" to Palette.Ok
        relay.state == RelayState.AUTH_FAILED -> "Credential rejected" to Palette.Danger
        relay.state == RelayState.NOT_CONFIGURED -> "Not paired" to Palette.Warn
        else -> "Connecting…" to Palette.Warn
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("DroidPilot", style = MaterialTheme.typography.headlineSmall)
                Text(settings.deviceName.ifBlank { android.os.Build.MODEL }, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (settings.browserJavascript) Pill("JS ON", Palette.Warn)
        }

        // ---- Start / Stop ----
        val pulse = rememberInfiniteTransition(label = "pulse")
        val a by pulse.animateFloat(0.35f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "a")
        val ring by animateColorAsState(stateColor, label = "ring")
        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(56.dp).clip(CircleShape).border(2.dp, ring, CircleShape), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(18.dp).alpha(if (running && relay.state == RelayState.CONNECTED) a else 1f).clip(CircleShape).background(ring))
                }
                Spacer(Modifier.size(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(stateText, style = MaterialTheme.typography.titleMedium)
                    Text(if (running) relay.detail.ifBlank { "Persistent notification is shown while running" } else "Claude cannot reach this phone",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(14.dp))
            if (running) {
                OutlinedButton(onClick = { AgentService.stop(ctx) }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Stop agent") }
            } else {
                Button(onClick = {
                    if (!actions.isNotificationGranted()) actions.requestNotifications()
                    if (settings.isRegistered) AgentService.start(ctx) else navigate(Tab.CONNECT)
                }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                    Text(if (settings.isRegistered) "Start agent" else "Pair with a relay first", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (pending.isNotEmpty()) {
            SectionCard("Waiting for your approval") {
                pending.forEach { p ->
                    StatusRow(p.title, "tap to review", Palette.Warn) {
                        ctx.startActivity(android.content.Intent(ctx, dev.droidpilot.agent.ConfirmationActivity::class.java)
                            .putExtra(dev.droidpilot.agent.ConfirmationActivity.EXTRA_ID, p.id))
                    }
                }
            }
        }

        SectionCard("Status") {
            StatusRow("Relay", when (relay.state) {
                RelayState.CONNECTED -> "connected${relay.latencyMs?.let { " · ${it}ms" } ?: ""}"
                RelayState.NOT_CONFIGURED -> "not paired"
                else -> relay.state.name.lowercase()
            }, if (relay.state == RelayState.CONNECTED) Palette.Ok else if (running) Palette.Warn else Palette.Muted) { navigate(Tab.CONNECT) }
            StatusRow("Claude connector", relay.lastClaudeCallAt?.let { "last call ${ago(it)} · ${relay.lastClaudeTool}" } ?: "no calls yet",
                if (relay.lastClaudeCallAt != null) Palette.Ok else Palette.Muted) { navigate(Tab.CONNECT) }
            StatusRow("Accessibility", if (a11y) "enabled" else "disabled · tap to enable", if (a11y) Palette.Ok else Palette.Danger, actions.openAccessibilitySettings)
            StatusRow("Screen capture", when {
                !settings.allowScreenCapture -> "not allowed"
                mp -> "allowed · MediaProjection active"
                a11y -> "allowed · via accessibility"
                else -> "allowed · needs accessibility"
            }, if (settings.allowScreenCapture && (a11y || mp)) Palette.Ok else Palette.Muted) { navigate(Tab.SETTINGS) }
            StatusRow("Browser", if (tabs.isEmpty()) "idle" else "${tabs.size} tab(s) · ${tabs.lastOrNull()?.url?.take(40) ?: ""}",
                if (tabs.isNotEmpty()) Palette.Info else Palette.Muted, actions.openBrowser)
            StatusRow("Last task", last?.let { "${it.tool} · ${if (it.ok) "ok" else it.error} · ${it.ms}ms · ${ago(it.at)}" } ?: "none",
                when { last == null -> Palette.Muted; last?.ok == true -> Palette.Ok; else -> Palette.Danger }) { navigate(Tab.LOG) }
        }

        SectionCard("Recent automation events", trailing = {
            Text("All", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.clickable { navigate(Tab.LOG) }.padding(4.dp))
        }) {
            if (events.isEmpty()) Text("Nothing yet.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            events.take(6).forEach { EventRow(it) }
        }

        OutlinedButton(onClick = actions.openBrowser, modifier = Modifier.fillMaxWidth()) { Text("Open DroidPilot browser") }
        Spacer(Modifier.height(8.dp).background(Color.Transparent))
    }
}
