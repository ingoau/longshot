package au.ingo.longshot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import au.ingo.longshot.LongshotApp
import au.ingo.longshot.data.AppSettings
import au.ingo.longshot.data.ButtonAction
import au.ingo.longshot.data.ButtonMapping
import au.ingo.longshot.data.DEFAULT_MENU
import au.ingo.longshot.data.ReviewDuration
import au.ingo.longshot.data.normalized
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(app: LongshotApp, modifier: Modifier) {
    val s by app.settings.settings.collectAsState()
    val scope = rememberCoroutineScope()
    fun update(t: (AppSettings) -> AppSettings) = scope.launch { app.settings.update(t) }

    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        SectionTitle("Preview")
        SwitchRow("Start live preview on open", s.startLiveOnOpen, "Otherwise the preview stays off until you press preview.") { v ->
            update { it.copy(startLiveOnOpen = v) }
        }
        SwitchRow("Fast preview", s.fastPreview, "Send black-and-white frames to colour watches too. Smaller, so faster.") { v ->
            update { it.copy(fastPreview = v) }
        }
        var contrast by remember(s.contrast) { mutableFloatStateOf(s.contrast.toFloat()) }
        Text("Contrast: ${contrast.roundToInt()}%", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
        Slider(
            value = contrast,
            onValueChange = { contrast = it },
            onValueChangeFinished = { update { it.copy(contrast = contrast.roundToInt()) } },
            valueRange = 50f..200f,
            steps = 5,
        )

        SectionTitle("Capture")
        ChoiceRow("Review after capture", ReviewDuration.entries, s.review, { it.label }) { v -> update { it.copy(review = v) } }
        SwitchRow("Vibrate on capture", s.vibrateOnCapture, "The watch vibrates only when the phone confirms the shutter press.") { v ->
            update { it.copy(vibrateOnCapture = v) }
        }
        SwitchRow(
            "Watch can launch camera", s.watchCanLaunchCamera,
            "Opening Longshot on the watch opens the default (or last used) camera app. Uses the lock screen camera when the phone is locked.",
        ) { v -> update { it.copy(watchCanLaunchCamera = v) } }

        SectionTitle("Watch buttons")
        val actions = ButtonAction.ALL_FIXED + (0 until ButtonAction.MAX_CUSTOM).map { ButtonAction.custom(it) }
        s.buttons.asList().forEachIndexed { slot, current ->
            ChoiceRow(ButtonMapping.SLOT_LABELS[slot], actions, current, { it.label }) { a ->
                update { it.copy(buttons = it.buttons.with(slot, a)) }
            }
        }
        Text(
            "Custom tap action N refers to the Nth tap action of the camera app in use. Every shutter press uses the self-timer when it's on.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row { SmallButton("Default buttons") { update { it.copy(buttons = ButtonMapping()) } } }

        SectionTitle("Default watch menu order")
        MenuOrderEditor(s.menuOrder.normalized()) { new -> update { it.copy(menuOrder = new) } }
        Row { SmallButton("Default order") { update { it.copy(menuOrder = DEFAULT_MENU) } } }
        Text(" ", modifier = Modifier.padding(bottom = 24.dp))
    }
}
