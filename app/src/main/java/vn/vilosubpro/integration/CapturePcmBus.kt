package vn.vilosubpro.integration

import vn.vilosubpro.ai.AudioFrame
import java.util.concurrent.CopyOnWriteArraySet

/**
 * In-process PCM fan-out. It deliberately avoids putting large PCM arrays in Intents/Broadcasts.
 * Listeners must process quickly; the downstream pipeline has its own bounded queue.
 */
object CapturePcmBus {
    fun interface Listener { fun onFrame(frame: AudioFrame) }
    fun interface StateListener { fun onCaptureStopped() }
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val stateListeners = CopyOnWriteArraySet<StateListener>()

    fun subscribe(listener: Listener) { listeners.add(listener) }
    fun unsubscribe(listener: Listener) { listeners.remove(listener) }
    fun subscribeState(listener: StateListener) { stateListeners.add(listener) }
    fun unsubscribeState(listener: StateListener) { stateListeners.remove(listener) }

    /** Called only after the capture reader has exited and its final PCM frame was published. */
    fun notifyCaptureStopped() {
        stateListeners.forEach { listener ->
            try { listener.onCaptureStopped() } catch (_: Exception) { /* isolate listeners */ }
        }
    }

    fun publish(frame: AudioFrame) {
        listeners.forEach { listener ->
            try { listener.onFrame(frame) } catch (_: Exception) { /* isolate listeners */ }
        }
    }
}
