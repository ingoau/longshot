package au.ingo.longshot.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import au.ingo.longshot.LongshotApp
import au.ingo.longshot.data.ButtonAction
import au.ingo.longshot.data.CameraProfile
import au.ingo.longshot.data.NormRect
import au.ingo.longshot.data.RegionMode
import au.ingo.longshot.data.ShutterMethod
import au.ingo.longshot.data.TapAction
import au.ingo.longshot.engine.Engine
import kotlinx.coroutines.launch
import java.util.Locale

private fun pct(v: Float) = String.format(Locale.US, "%.0f%%", v * 100)

@Composable
fun ProfileScreen(app: LongshotApp, profileId: String, modifier: Modifier, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val settings by app.settings.settings.collectAsState()
    val scope = rememberCoroutineScope()
    val profile = settings.profile(profileId) ?: run {
        Text("This camera app was removed.", modifier.padding(16.dp))
        return
    }
    var addingAction by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(profile.shutterMethod != ShutterMethod.AUTO) }

    fun update(t: (CameraProfile) -> CameraProfile) = scope.launch { app.settings.updateProfile(profileId, t) }
    fun run(error: String?) {
        if (error != null) Toast.makeText(ctx, error, Toast.LENGTH_LONG).show()
    }

    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Text(profile.label, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 12.dp))
        Text(profile.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        SwitchRow(
            "Link watch app", profile.linkWatchApp,
            "Open the watch app when this camera comes to the front, and close it again when it leaves (only if Longshot opened it).",
        ) { v -> update { it.copy(linkWatchApp = v) } }
        SwitchRow(
            "Default camera", settings.defaultProfileId == profile.id,
            "Opened when you start Longshot on the watch and \"Watch can launch camera\" is on.",
        ) { v -> scope.launch { app.settings.update { it.copy(defaultProfileId = if (v) profile.id else null) } } }

        SectionTitle("Shutter")
        Text(
            "Longshot first looks for a shutter button it can press, then taps the calibrated spot, then sends a headset key.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            profile.shutterTap?.let { "Calibrated tap at ${pct(it.x)}, ${pct(it.y)}" } ?: "Tap position not calibrated",
            modifier = Modifier.padding(vertical = 6.dp),
        )
        FlowRow {
            SmallButton("Calibrate shutter") { run(app.engine.calibrate(profileId, Engine.CalTarget.SHUTTER)) }
            SmallButton("Test shutter") { run(app.engine.test(profileId)) }
        }

        SectionTitle("Preview region")
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = profile.regionMode == RegionMode.AUTO, onClick = { update { it.copy(regionMode = RegionMode.AUTO) } })
            Text("Auto (largest camera preview view)")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(
                selected = profile.regionMode == RegionMode.CUSTOM,
                onClick = { update { it.copy(regionMode = RegionMode.CUSTOM, customRegion = it.customRegion ?: NormRect.FULL) } },
            )
            Text("Custom rectangle")
        }
        if (profile.regionMode == RegionMode.CUSTOM) {
            val r = profile.customRegion ?: NormRect.FULL
            Text("${pct(r.left)}, ${pct(r.top)} → ${pct(r.right)}, ${pct(r.bottom)}", style = MaterialTheme.typography.bodySmall)
            FlowRow {
                SmallButton("Draw region") { run(app.engine.calibrate(profileId, Engine.CalTarget.REGION)) }
                SmallButton("Full screen") { update { it.copy(customRegion = NormRect.FULL) } }
            }
        }

        SectionTitle("Custom tap actions")
        Text(
            "Named spots Longshot can tap for you (e.g. switch lens, flash). Use them from the watch menu or map them to buttons.",
            style = MaterialTheme.typography.bodySmall,
        )
        profile.customActions.forEachIndexed { i, a ->
            Column(Modifier.padding(vertical = 6.dp)) {
                Text("${i + 1}. ${a.name}", style = MaterialTheme.typography.bodyLarge)
                Text(
                    a.position?.let { "At ${pct(it.x)}, ${pct(it.y)}" } ?: "Not calibrated",
                    style = MaterialTheme.typography.bodySmall,
                )
                FlowRow {
                    SmallButton("Set position") { run(app.engine.calibrate(profileId, Engine.CalTarget.ACTION, i)) }
                    SmallButton("Test", enabled = a.position != null) { run(app.engine.test(profileId, i)) }
                    SmallButton("Delete") { update { p -> p.copy(customActions = p.customActions.filterIndexed { k, _ -> k != i }) } }
                }
            }
        }
        SmallButton("Add tap action", enabled = profile.customActions.size < ButtonAction.MAX_CUSTOM) { addingAction = true }

        SectionTitle("Watch menu order")
        SwitchRow("Use the global default order", profile.menuOrder == null) { v ->
            update { it.copy(menuOrder = if (v) null else settings.menuOrder) }
        }
        profile.menuOrder?.let { order ->
            MenuOrderEditor(order) { new -> update { it.copy(menuOrder = new) } }
        }

        SectionTitle("Advanced")
        SwitchRow("Show advanced options", showAdvanced) { showAdvanced = it }
        if (showAdvanced) {
            Text("Shutter method", style = MaterialTheme.typography.bodyLarge)
            ShutterMethod.entries.forEach { m ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = profile.shutterMethod == m, onClick = { update { it.copy(shutterMethod = m) } })
                    Text(m.label)
                }
            }
            Text(
                "The headset key needs Android 12 or newer, and only works in camera apps that take a photo on a headset button press.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        HorizontalDivider(Modifier.padding(vertical = 16.dp))
        FlowRow {
            SmallButton("Reset to global defaults") { confirmReset = true }
            SmallButton("Remove camera app") { confirmDelete = true }
        }
        Text(" ", modifier = Modifier.padding(bottom = 24.dp))
    }

    if (addingAction) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addingAction = false },
            title = { Text("New tap action") },
            text = {
                OutlinedTextField(value = name, onValueChange = { name = it.take(24) }, label = { Text("Name, e.g. Switch lens") }, singleLine = true)
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    addingAction = false
                    val index = profile.customActions.size
                    scope.launch {
                        app.settings.updateProfile(profileId) { it.copy(customActions = it.customActions + TapAction(name.trim())) }
                        run(app.engine.calibrate(profileId, Engine.CalTarget.ACTION, index))
                    }
                }) { Text("Add and set position") }
            },
            dismissButton = { TextButton(onClick = { addingAction = false }) { Text("Cancel") } },
        )
    }
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset ${profile.label}?") },
            text = { Text("Clears calibration, preview region, tap actions and the menu order override for this camera app.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    update { it.resetToDefaults() }
                }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Remove ${profile.label}?") },
            text = { Text("Longshot will stop controlling this app.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        app.settings.update { s ->
                            s.copy(
                                profiles = s.profiles.filter { it.id != profileId },
                                defaultProfileId = s.defaultProfileId.takeIf { it != profileId },
                                lastUsedProfileId = s.lastUsedProfileId.takeIf { it != profileId },
                            )
                        }
                        onClose()
                    }
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}
