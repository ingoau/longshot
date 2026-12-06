package au.ingo.longshot.pebble

import au.ingo.longshot.LongshotApp
import io.rebble.pebblekit2.client.BasePebbleListenerService
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.ReceiveResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import java.util.UUID

/** Bound by the Pebble app while the Longshot watch app is open; forwards everything to the Engine. */
class PebbleListenerService : BasePebbleListenerService() {
    private val engine get() = (application as LongshotApp).engine

    override suspend fun onMessageReceived(watchappUUID: UUID, data: PebbleDictionary, watch: WatchIdentifier): ReceiveResult {
        if (watchappUUID != Protocol.APP_UUID) return ReceiveResult.Nack
        engine.onWatchMessage(data)
        return ReceiveResult.Ack
    }

    override fun onAppOpened(watchappUUID: UUID, watch: WatchIdentifier) {
        if (watchappUUID == Protocol.APP_UUID) engine.onWatchAppOpened()
    }

    override fun onAppClosed(watchappUUID: UUID, watch: WatchIdentifier) {
        if (watchappUUID == Protocol.APP_UUID) engine.onWatchAppClosed()
    }
}
