package au.ingo.longshot.ui

import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import au.ingo.longshot.LongshotApp
import au.ingo.longshot.data.CameraProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

data class AppEntry(val pkg: String, val label: String, val isCamera: Boolean)

/** Launchable apps, with apps that handle the still-image camera / image capture intents first. */
fun loadApps(ctx: Context): List<AppEntry> {
    val pm = ctx.packageManager
    val cameraPkgs = listOf(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA, MediaStore.ACTION_IMAGE_CAPTURE)
        .flatMap { pm.queryIntentActivities(Intent(it), 0) }
        .map { it.activityInfo.packageName }
        .toSet()
    val launchable = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { it.activityInfo.packageName }
    return (cameraPkgs + launchable).distinct()
        .filter { it != ctx.packageName }
        .mapNotNull { pkg ->
            runCatching {
                AppEntry(pkg, pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString(), pkg in cameraPkgs)
            }.getOrNull()
        }
        .sortedWith(compareBy<AppEntry> { !it.isCamera }.thenBy { it.label.lowercase() })
}

@Composable
fun CamerasScreen(app: LongshotApp, modifier: Modifier, onOpen: (String) -> Unit) {
    val settings by app.settings.settings.collectAsState()
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf(false) }

    Column(modifier.padding(horizontal = 16.dp)) {
        Text(
            "Camera apps Longshot can control. Each has its own shutter calibration, preview region and tap actions.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(vertical = 12.dp),
        )
        Button(onClick = { picking = true }) { Text("Add camera app") }
        LazyColumn(Modifier.padding(top = 8.dp)) {
            items(settings.profiles, key = { it.id }) { p ->
                ListItem(
                    headlineContent = { Text(p.label) },
                    supportingContent = {
                        val tags = buildList {
                            if (settings.defaultProfileId == p.id) add("default")
                            if (p.linkWatchApp) add("linked")
                            add(if (p.shutterTap != null) "shutter calibrated" else "shutter not calibrated")
                            if (p.customActions.isNotEmpty()) add("${p.customActions.size} tap action(s)")
                        }
                        Text(tags.joinToString(" · "))
                    },
                    modifier = Modifier.clickable { onOpen(p.id) },
                )
                HorizontalDivider()
            }
        }
        if (settings.profiles.isEmpty()) {
            Text("No camera apps yet.", modifier = Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (picking) {
        AppPickerDialog(
            exclude = settings.profiles.map { it.packageName }.toSet(),
            onDismiss = { picking = false },
            onPick = { entry ->
                picking = false
                val id = UUID.randomUUID().toString()
                scope.launch {
                    app.settings.update { s ->
                        s.copy(
                            profiles = s.profiles + CameraProfile(id = id, packageName = entry.pkg, label = entry.label),
                            defaultProfileId = s.defaultProfileId ?: id,
                        )
                    }
                    onOpen(id)
                }
            },
        )
    }
}

@Composable
private fun AppPickerDialog(exclude: Set<String>, onDismiss: () -> Unit, onPick: (AppEntry) -> Unit) {
    val ctx = LocalContext.current
    var apps by remember { mutableStateOf<List<AppEntry>?>(null) }
    LaunchedEffect(Unit) { apps = withContext(Dispatchers.IO) { loadApps(ctx) }.filter { it.pkg !in exclude } }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text("Choose an app") },
        text = {
            val list = apps
            if (list == null) {
                Text("Loading apps...")
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                    val cams = list.filter { it.isCamera }
                    val others = list.filter { !it.isCamera }
                    if (cams.isNotEmpty()) item { SectionTitle("Detected camera apps") }
                    items(cams, key = { "c" + it.pkg }) { e -> AppRow(e, onPick) }
                    item { SectionTitle("Other apps") }
                    items(others, key = { "o" + it.pkg }) { e -> AppRow(e, onPick) }
                }
            }
        },
    )
}

@Composable
private fun AppRow(e: AppEntry, onPick: (AppEntry) -> Unit) {
    ListItem(
        headlineContent = { Text(e.label) },
        supportingContent = { Text(e.pkg, style = MaterialTheme.typography.bodySmall) },
        modifier = Modifier.clickable { onPick(e) },
    )
}
