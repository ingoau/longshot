package au.ingo.longshot.ui

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import au.ingo.longshot.LongshotApp
import au.ingo.longshot.engine.LongshotAccessibilityService
import io.rebble.pebblekit2.model.ConnectedWatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn

private const val PEBBLE_APP_PACKAGE = "coredevices.coreapp"

fun isAccessibilityEnabled(ctx: Context): Boolean {
    val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
    val me = ComponentName(ctx, LongshotAccessibilityService::class.java)
    return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
}

fun openAccessibilitySettings(ctx: Context) {
    val component = ComponentName(ctx, LongshotAccessibilityService::class.java).flattenToString()
    // The fragment args deep-link to (and highlight) our service on most devices.
    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
        putExtra(":settings:fragment_args_key", component)
        putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", component) })
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    // Android 13+ can open the service's own details page directly.
    if (Build.VERSION.SDK_INT >= 33) {
        val details = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS").apply {
            putExtra(Intent.EXTRA_COMPONENT_NAME, component)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { ctx.startActivity(details) }.isSuccess) return
    }
    ctx.startActivity(intent)
}

private fun isPackageInstalled(ctx: Context, pkg: String) =
    runCatching { ctx.packageManager.getPackageInfo(pkg, 0) }.isSuccess

@SuppressLint("BatteryLife")
private fun requestBatteryExemption(ctx: Context) {
    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
    runCatching { ctx.startActivity(intent) }.onFailure {
        ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }
}

@Composable
private fun StatusLine(ok: Boolean, title: String, detail: String) {
    Row {
        Text(if (ok) "✓ " else "✗ ", color = if (ok) Color(0xFF2E9D4F) else Color(0xFFD0453A), style = MaterialTheme.typography.titleMedium)
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun StatusScreen(app: LongshotApp, modifier: Modifier) {
    val ctx = LocalContext.current
    val settings by app.settings.settings.collectAsState()
    val engineState by app.engine.state.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    val a11yOn = remember(refresh, engineState.serviceConnected) { isAccessibilityEnabled(ctx) }
    val batteryOk = remember(refresh) { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
    val pebbleAppInstalled = remember(refresh) { isPackageInstalled(ctx, PEBBLE_APP_PACKAGE) }
    var watches by remember { mutableStateOf<List<ConnectedWatch>?>(null) }
    LaunchedEffect(refresh) {
        app.link.connectedWatches().flowOn(Dispatchers.IO).collect { watches = it }
    }

    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        SectionTitle("Setup")
        InfoCard {
            StatusLine(
                a11yOn && engineState.serviceConnected,
                "Accessibility service",
                when {
                    engineState.serviceConnected -> "Running"
                    a11yOn -> "Enabled, waiting for Android to start it"
                    else -> "Off. Longshot needs it to press the shutter and show the preview."
                },
            )
            Row { SmallButton("Open accessibility settings") { openAccessibilitySettings(ctx) } }
        }
        if (!a11yOn && Build.VERSION.SDK_INT >= 33) {
            InfoCard {
                Text("Toggle greyed out? (Android 13+)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Android blocks accessibility access for apps installed outside an app store (\"Restricted setting\"). " +
                        "To allow it: open App info for Longshot, tap the ⋮ menu (top right), choose \"Allow restricted settings\" " +
                        "and confirm. Then go back and turn on the Longshot accessibility service. On some phones the menu " +
                        "item only appears after you have tried to turn on the service once.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row {
                    SmallButton("Open App info") {
                        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
                    }
                }
            }
        }
        InfoCard {
            StatusLine(
                batteryOk,
                "Battery optimisation exemption",
                if (batteryOk) "Exempt, so the watch link stays responsive" else "Recommended, so Android doesn't delay messages from the watch",
            )
            if (!batteryOk) Row { SmallButton("Allow") { requestBatteryExemption(ctx) } }
        }
        InfoCard {
            val list = watches.orEmpty()
            StatusLine(
                list.isNotEmpty(),
                "Pebble connected",
                when {
                    !pebbleAppInstalled -> "The Pebble app (Core Devices) isn't installed"
                    watches == null -> "Checking..."
                    list.isEmpty() -> "No watch connected in the Pebble app"
                    else -> list.joinToString { "${it.name} (${it.platform})" }
                },
            )
        }
        InfoCard {
            val seen = settings.watchAppLastSeen
            StatusLine(
                seen > 0,
                "Watch app installed",
                when {
                    engineState.watchAppOpen -> "Open on the watch now"
                    seen > 0 -> "Last opened " + DateUtils.getRelativeTimeSpanString(seen) +
                        (settings.watchPlatform?.let { " on $it" } ?: "")
                    else -> "Not seen yet"
                },
            )
            Text(
                "To install it, download longshot.pbw from the GitHub release (or the CI artifact) and open it on your phone " +
                    "with the Pebble app; it will sideload it to the watch. Developers can also run `pebble install --phone <ip>`.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row { SmallButton("Open on watch") { app.engine.openWatchApp() } }
        }

        SectionTitle("How it works")
        Text(
            "Add your camera app under Cameras. When it comes to the front, the Longshot watch app opens " +
                "(if \"Link watch app\" is on). On the watch: Up shows a preview, hold Up for live preview, Select takes " +
                "a photo, hold Select for the self-timer, Down opens the menu. Longshot never captures or taps " +
                "anything unless that camera app is in front.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "Foreground app: ${engineState.foreground ?: "unknown"}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 16.dp),
        )
    }
}
