package dev.droidpilot.agent

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.ui.theme.DroidPilotTheme
import dev.droidpilot.ui.theme.Palette
import kotlinx.coroutines.delay

class ConfirmationActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Approval screens must not be captured by our own (or anyone's) screenshots.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val confirmations = DroidPilotApp.instance.confirmations
        setContent {
            DroidPilotTheme {
                val pending by confirmations.pending.collectAsState()
                val wanted = intent.getStringExtra(EXTRA_ID)
                val item = pending.firstOrNull { it.id == wanted } ?: pending.firstOrNull()
                LaunchedEffect(item == null) { if (item == null) finish() }
                if (item != null) ConfirmCard(item,
                    onDecision = { approved ->
                        val accepted = confirmations.resolve(item.id, approved)
                        if (!accepted) android.widget.Toast.makeText(this, "Unlock your phone to approve", android.widget.Toast.LENGTH_SHORT).show()
                    })
            }
        }
    }

    companion object { const val EXTRA_ID = "confirmation_id" }
}

@Composable
private fun ConfirmCard(p: PendingConfirmation, onDecision: (Boolean) -> Unit) {
    var armed by remember(p.id) { mutableStateOf(false) }
    var remaining by remember(p.id) { mutableStateOf(((p.expiresAt - System.currentTimeMillis()) / 1000).toInt()) }
    LaunchedEffect(p.id) {
        delay(1200) // guard against an accidental tap carried over from the previous screen
        armed = true
        while (remaining > 0) { delay(1000); remaining = ((p.expiresAt - System.currentTimeMillis()) / 1000).toInt() }
    }
    val danger = p.category == Category.DESTRUCTIVE
    Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.large, tonalElevation = 6.dp) {
        Column(Modifier.padding(24.dp)) {
            Text(if (danger) "DESTRUCTIVE ACTION" else "APPROVAL NEEDED", style = MaterialTheme.typography.labelMedium,
                color = if (danger) Palette.Danger else Palette.Warn, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text("Claude wants to: ${p.title}", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            Text(p.summary, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
            p.consequence?.let {
                Spacer(Modifier.height(12.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Danger)
            }
            Spacer(Modifier.height(8.dp))
            Text("Tool: ${p.tool} · auto-deny in ${remaining.coerceAtLeast(0)}s", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { onDecision(false) }, modifier = Modifier.weight(1f)) { Text("Deny") }
                Button(onClick = { onDecision(true) }, enabled = armed, modifier = Modifier.weight(1f),
                    colors = if (danger) ButtonDefaults.buttonColors(containerColor = Palette.Danger) else ButtonDefaults.buttonColors()) {
                    Text("Approve")
                }
            }
        }
    }
}
