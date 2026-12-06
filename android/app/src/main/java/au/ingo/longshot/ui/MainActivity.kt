package au.ingo.longshot.ui

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import au.ingo.longshot.LongshotApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { LongshotTheme { LongshotRoot(application as LongshotApp) } }
    }
}

@Composable
fun LongshotTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme(primary = Color(0xFFFF8A3D))
        else -> lightColorScheme(primary = Color(0xFFC24E00))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

private enum class Tab(val title: String) { STATUS("Status"), CAMERAS("Cameras"), SETTINGS("Settings") }

@Composable
private fun LongshotRoot(app: LongshotApp) {
    var tab by rememberSaveable { mutableStateOf(Tab.STATUS) }
    var openProfile by rememberSaveable { mutableStateOf<String?>(null) }

    BackHandler(enabled = openProfile != null) { openProfile = null }

    Scaffold(
        topBar = { TopAppBar(title = { Text(if (openProfile != null) "Camera app" else "Longshot") }) },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = {
                            tab = t
                            openProfile = null
                        },
                        icon = {
                            Icon(
                                when (t) {
                                    Tab.STATUS -> Icons.Default.Info
                                    Tab.CAMERAS -> Icons.AutoMirrored.Filled.List
                                    Tab.SETTINGS -> Icons.Default.Settings
                                },
                                contentDescription = null,
                            )
                        },
                        label = { Text(t.title) },
                    )
                }
            }
        },
    ) { padding ->
        val m = Modifier.padding(padding)
        when {
            openProfile != null -> ProfileScreen(app, openProfile!!, m, onClose = { openProfile = null })
            tab == Tab.STATUS -> StatusScreen(app, m)
            tab == Tab.CAMERAS -> CamerasScreen(app, m, onOpen = { openProfile = it })
            else -> SettingsScreen(app, m)
        }
    }
}
