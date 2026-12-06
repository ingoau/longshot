package au.ingo.longshot.pebble

import android.content.Context
import android.util.Log
import io.rebble.pebblekit2.client.DefaultPebbleInfoRetriever
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.model.ConnectedWatch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Thin wrapper around PebbleKit Android 2: one message in flight at a time. */
class WatchLink(private val context: Context) {
    private val sender by lazy { DefaultPebbleSender(context) }
    private val mutex = Mutex()

    enum class Delivery { SENT, APP_GONE, FAILED }

    suspend fun send(message: Map<UInt, PebbleDictionaryItem>): Delivery = mutex.withLock {
        val results = runCatching { sender.sendDataToPebble(Protocol.APP_UUID, message) }
            .onFailure { Log.w(TAG, "send failed", it) }
            .getOrNull()
        when {
            results.isNullOrEmpty() -> Delivery.APP_GONE
            results.values.any { it is TransmissionResult.Success } -> Delivery.SENT
            results.values.all {
                it is TransmissionResult.FailedDifferentAppOpen || it is TransmissionResult.FailedWatchNotConnected
            } -> Delivery.APP_GONE
            else -> {
                Log.w(TAG, "send result: $results")
                Delivery.FAILED
            }
        }
    }

    suspend fun startApp(): Boolean = runCatching { sender.startAppOnTheWatch(Protocol.APP_UUID) }
        .onFailure { Log.w(TAG, "start app failed", it) }
        .getOrNull()?.values?.any { it is TransmissionResult.Success } == true

    suspend fun stopApp(): Boolean = runCatching { sender.stopAppOnTheWatch(Protocol.APP_UUID) }
        .onFailure { Log.w(TAG, "stop app failed", it) }
        .getOrNull()?.values?.any { it is TransmissionResult.Success } == true

    /** Connected watches, or an empty flow if the Pebble app isn't reachable. Collect off the main thread. */
    fun connectedWatches(): Flow<List<ConnectedWatch>> = runCatching {
        DefaultPebbleInfoRetriever(context).getConnectedWatches()
    }.getOrElse { emptyFlow() }.catch { Log.w(TAG, "watch info failed", it); emit(emptyList()) }

    companion object {
        private const val TAG = "LongshotLink"

        fun u8(v: Int) = PebbleDictionaryItem.UInt8(v.coerceIn(0, 255).toUByte())
        fun i32(v: Int) = PebbleDictionaryItem.Int32(v)
        fun u32(v: Long) = PebbleDictionaryItem.UInt32(v.coerceIn(0, 0xffffffffL).toUInt())
        fun text(s: String, maxBytes: Int = 120): PebbleDictionaryItem.Text {
            var t = s
            while (t.toByteArray(Charsets.UTF_8).size > maxBytes) t = t.dropLast(1)
            return PebbleDictionaryItem.Text(t)
        }
        fun bytes(b: ByteArray) = PebbleDictionaryItem.Bytes(b)

        fun intOf(item: PebbleDictionaryItem?): Int = when (item) {
            is PebbleDictionaryItem.UInt32 -> item.value.toInt()
            is PebbleDictionaryItem.Int32 -> item.value
            is PebbleDictionaryItem.UInt16 -> item.value.toInt()
            is PebbleDictionaryItem.Int16 -> item.value.toInt()
            is PebbleDictionaryItem.UInt8 -> item.value.toInt()
            is PebbleDictionaryItem.Int8 -> item.value.toInt()
            else -> 0
        }

        fun textOf(item: PebbleDictionaryItem?): String = (item as? PebbleDictionaryItem.Text)?.value.orEmpty()
    }
}
