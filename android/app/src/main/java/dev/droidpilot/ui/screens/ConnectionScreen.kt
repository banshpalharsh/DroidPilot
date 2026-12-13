package dev.droidpilot.ui.screens

import dev.droidpilot.core.sys
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.agent.AgentService
import dev.droidpilot.relay.RelayState
import dev.droidpilot.ui.SectionCard
import dev.droidpilot.ui.StatusRow
import dev.droidpilot.ui.ago
import dev.droidpilot.ui.theme.CodeStyle
import dev.droidpilot.ui.theme.Mono
import dev.droidpilot.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ConnectionScreen(modifier: Modifier) {
    val app = DroidPilotApp.instance
    val settings by app.settings.state.collectAsState()
    val status by app.relay.status.collectAsState()
    val running by AgentService.running.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    fun copy(label: String, text: String) {
        ctx.sys<ClipboardManager>().setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(ctx, "$label copied", Toast.LENGTH_SHORT).show()
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Connection", style = MaterialTheme.typography.headlineSmall)

        if (!settings.isRegistered) {
            var url by remember { mutableStateOf("") }
            var key by remember { mutableStateOf("") }
            var name by remember { mutableStateOf(android.os.Build.MODEL) }
            var busy by remember { mutableStateOf(false) }
            var error by remember { mutableStateOf<String?>(null) }
            SectionCard("1 · Register this phone with your relay") {
                Text("Use the HTTPS address of the relay you deployed and the RELAY_SETUP_KEY you set there. The key is only sent once; the phone then keeps a device credential in the Android Keystore.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(url, { url = it }, label = { Text("Relay URL") }, placeholder = { Text("https://droidpilot-relay.onrender.com") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(key, { key = it }, label = { Text("Setup key") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Device name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = Palette.Danger, style = MaterialTheme.typography.bodySmall) }
                Spacer(Modifier.height(12.dp))
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Button(enabled = !busy && url.isNotBlank() && key.length >= 12, modifier = Modifier.fillMaxWidth(), onClick = {
                    busy = true; error = null
                    scope.launch {
                        app.relay.register(url, key.trim(), name.trim().ifBlank { "Android" })
                            .onSuccess { key = ""; AgentService.start(ctx) }
                            .onFailure { error = it.message ?: it.javaClass.simpleName }
                        busy = false
                    }
                }) { Text("Register device") }
            }
        } else {

        val mcpUrl = settings.relayUrl + "/mcp"
        SectionCard("Relay") {
            StatusRow("State", status.state.name.lowercase().replace('_', ' '), when (status.state) {
                RelayState.CONNECTED -> Palette.Ok; RelayState.AUTH_FAILED -> Palette.Danger; else -> Palette.Warn })
            StatusRow("Relay URL", settings.relayUrl, Palette.Info) { copy("Relay URL", settings.relayUrl) }
            StatusRow("Device id", settings.deviceId, Palette.Muted)
            StatusRow("Latency", status.latencyMs?.let { "$it ms" } ?: "—", Palette.Muted)
            StatusRow("Relay version", status.relayVersion ?: "—", Palette.Muted)
            if (!running) {
                Spacer(Modifier.height(8.dp))
                Button(onClick = { AgentService.start(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Start agent to connect") }
            }
        }

        SectionCard("Claude connector") {
            Text("In Claude: Settings → Connectors → Add custom connector, name it DroidPilot and paste this URL:",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Text(mcpUrl, style = CodeStyle, modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceVariant).padding(10.dp))
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { copy("MCP URL", mcpUrl) }, modifier = Modifier.fillMaxWidth()) { Text("Copy MCP URL") }
            Spacer(Modifier.height(6.dp))
            StatusRow("Last Claude call", status.lastClaudeCallAt?.let { "${ago(it)} · ${status.lastClaudeTool}" } ?: "none yet",
                if (status.lastClaudeCallAt != null) Palette.Ok else Palette.Muted)
        }

        SectionCard("2 · Pair with Claude") {
            Text("When Claude opens the DroidPilot authorization page, generate a code here and type it there. Codes last 5 minutes and work once.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            val pairing = status.pairing
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(pairing) { while (pairing != null) { now = System.currentTimeMillis(); delay(1000) } }
            if (pairing != null && pairing.expiresAt > now) {
                Text(pairing.code, fontFamily = Mono, fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp,
                    textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.primary, modifier = Modifier.fillMaxWidth())
                Text("expires in ${(pairing.expiresAt - now) / 1000}s", textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { copy("Pairing code", pairing.code) }, modifier = Modifier.weight(1f)) { Text("Copy") }
                    OutlinedButton(onClick = { app.relay.clearPairingCode() }, modifier = Modifier.weight(1f)) { Text("Hide") }
                }
            } else {
                Button(enabled = status.state == RelayState.CONNECTED, onClick = {
                    if (!app.relay.requestPairingCode()) Toast.makeText(ctx, "Not connected to the relay", Toast.LENGTH_SHORT).show()
                }, modifier = Modifier.fillMaxWidth()) { Text(if (status.state == RelayState.CONNECTED) "Generate pairing code" else "Connect first") }
            }
        }

        var confirmForget by remember { mutableStateOf(false) }
        SectionCard("Credentials") {
            OutlinedButton(onClick = {
                val ok = app.relay.revokeClaudeSessions()
                Toast.makeText(ctx, if (ok) "All Claude sessions for this phone revoked" else "Not connected", Toast.LENGTH_SHORT).show()
            }, modifier = Modifier.fillMaxWidth()) { Text("Revoke all Claude sessions") }
            OutlinedButton(onClick = {
                Toast.makeText(ctx, if (app.relay.rotateNow()) "Rotation requested" else "Not connected", Toast.LENGTH_SHORT).show()
            }, modifier = Modifier.fillMaxWidth()) { Text("Rotate device credential") }
            OutlinedButton(onClick = { app.relay.requestRemoteAudit() }, modifier = Modifier.fillMaxWidth()) { Text("Fetch relay audit log") }
            TextButton(onClick = { confirmForget = true }, modifier = Modifier.fillMaxWidth()) { Text("Unregister this device", color = Palette.Danger) }
            if (status.remoteAudit.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(status.remoteAudit.joinToString("\n"), style = CodeStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (confirmForget) AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Unregister device?") },
            text = { Text("The relay revokes this phone's credential and every Claude session bound to it. You will need the setup key to register again.") },
            confirmButton = { TextButton(onClick = {
                confirmForget = false
                if (!app.relay.unregisterDevice()) app.relay.forget()
                AgentService.stop(ctx)
            }) { Text("Unregister", color = Palette.Danger) } },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
        )
        }
    }
}
