package au.ingo.longshot

import android.app.Application
import au.ingo.longshot.data.SettingsRepository
import au.ingo.longshot.engine.Engine
import au.ingo.longshot.pebble.WatchLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class LongshotApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var settings: SettingsRepository
        private set
    lateinit var link: WatchLink
        private set
    lateinit var engine: Engine
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsRepository(this, scope)
        link = WatchLink(this)
        engine = Engine(this, settings, link, scope)
    }
}
