package dev.droidpilot.ui

import dev.droidpilot.core.sys
import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.ContextCompat
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.core.FileRoot
import dev.droidpilot.ui.screens.ConnectionScreen
import dev.droidpilot.ui.screens.DashboardScreen
import dev.droidpilot.ui.screens.InspectScreen
import dev.droidpilot.ui.screens.LogScreen
import dev.droidpilot.ui.screens.SettingsScreen
import dev.droidpilot.ui.theme.DroidPilotTheme

enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Filled.Home),
    CONNECT("Connect", Icons.Filled.Share),
    INSPECT("Inspect", Icons.Filled.Search),
    LOG("Activity", Icons.AutoMirrored.Filled.List),
    SETTINGS("Settings", Icons.Filled.Settings),
}

/** Platform actions the screens can trigger (permission prompts, system settings, pickers). */
class UiActions(
    val requestNotifications: () -> Unit,
    val openAccessibilitySettings: () -> Unit,
    val requestBatteryExemption: () -> Unit,
    val pickFolder: () -> Unit,
    val requestMediaProjection: () -> Unit,
    val openBrowser: () -> Unit,
    val isNotificationGranted: () -> Boolean,
    val isBatteryExempt: () -> Boolean,
)

class MainActivity : ComponentActivity() {
    private val app get() = DroidPilotApp.instance

    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val folderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val base = (uri.lastPathSegment ?: "folder").substringAfterLast(':').substringAfterLast('/').ifBlank { "folder" }
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        app.settings.update { s ->
            var name = base; var i = 2
            while (s.fileRoots.any { it.name == name }) name = "$base-${i++}"
            s.copy(fileRoots = s.fileRoots + FileRoot(name, uri))
        }
        app.log.security("Folder authorised for Claude", base)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val actions = UiActions(
            requestNotifications = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
            openAccessibilitySettings = { startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) },
            requestBatteryExemption = ::requestBatteryExemption,
            pickFolder = { folderLauncher.launch(null) },
            requestMediaProjection = { startActivity(Intent(this, dev.droidpilot.capture.CaptureRequestActivity::class.java)) },
            openBrowser = { startActivity(Intent(this, dev.droidpilot.browser.BrowserActivity::class.java)) },
            isNotificationGranted = { ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED },
            isBatteryExempt = { sys<PowerManager>().isIgnoringBatteryOptimizations(packageName) },
        )
        setContent {
            val settings by app.settings.state.collectAsState()
            DroidPilotTheme(dark = settings.darkTheme) {
                var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
                BackHandler(enabled = tab != Tab.HOME) { tab = Tab.HOME }
                Scaffold(bottomBar = {
                    NavigationBar {
                        Tab.entries.forEach { t ->
                            NavigationBarItem(selected = tab == t, onClick = { tab = t },
                                icon = { Icon(t.icon, contentDescription = t.label) }, label = { Text(t.label) })
                        }
                    }
                }) { pad ->
                    val m = Modifier.padding(pad)
                    when (tab) {
                        Tab.HOME -> DashboardScreen(m, actions) { tab = it }
                        Tab.CONNECT -> ConnectionScreen(m)
                        Tab.INSPECT -> InspectScreen(m, actions)
                        Tab.LOG -> LogScreen(m)
                        Tab.SETTINGS -> SettingsScreen(m, actions)
                    }
                }
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        val pm = sys<PowerManager>()
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } else {
            startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }
}
