package dev.floatdesk.client.input

import android.os.SystemClock
import android.util.Log
import androidx.xr.arcore.Hand
import androidx.xr.arcore.HandJointType
import androidx.xr.arcore.TrackingState
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.surface.distance
import dev.floatdesk.client.surface.toArray
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The fingers of a tracked hand, or null if a needed joint is missing. */
private fun fingerSample(state: Hand.State): FingerPinch? {
    if (state.trackingState != TrackingState.TRACKING) return null
    val joints = state.handJoints
    val thumb = joints[HandJointType.THUMB_TIP]?.translation ?: return null
    val index = joints[HandJointType.INDEX_TIP]?.translation ?: return null
    val middle = joints[HandJointType.MIDDLE_TIP]?.translation ?: return null
    return FingerPinch(
        distance(thumb, index),
        distance(thumb, middle),
        (joints[HandJointType.PALM]?.translation ?: joints[HandJointType.WRIST]?.translation)
            ?.toArray(),
    )
}

/** Every finger that could close on the thumb, from the index to the little finger. */
private val pinchTips =
    listOf(
        HandJointType.INDEX_TIP,
        HandJointType.MIDDLE_TIP,
        HandJointType.RING_TIP,
        HandJointType.LITTLE_TIP,
    )

/**
 * Log how far each finger tip is from the thumb and from the palm, in millimeters, around a pinch.
 * The palm distances tell a pinch from a closing fist.
 */
private fun recordFingers(side: String, state: Hand.State, at: Long, source: String) {
    if (state.trackingState != TrackingState.TRACKING) return
    val joints = state.handJoints
    val thumb = joints[HandJointType.THUMB_TIP]?.translation ?: return
    val tips = pinchTips.map { joints[it]?.translation }
    val toThumb = tips.map { tip -> tip?.let { distance(thumb, it) } }
    val nearest = toThumb.filterNotNull().minOrNull() ?: return
    if (!HandRecording.sample(side, nearest, at)) return
    val palm = joints[HandJointType.PALM]?.translation
    val toPalm = tips.map { tip -> if (tip == null || palm == null) null else distance(palm, tip) }
    fun millimeters(values: List<Float?>) =
        values.joinToString(",") { value ->
            value?.let { "%.1f".format(Locale.ROOT, it * 1000) } ?: "-"
        }
    Log.i(
        "FloatdeskPinch",
        "fingers side=$side at=$at source=$source thumbMm=${millimeters(toThumb)} palmMm=${millimeters(toPalm)}",
    )
}

private fun unavailableReason(state: Hand.State): String {
    if (state.trackingState != TrackingState.TRACKING)
        return "tracking-${state.trackingState.toString().lowercase()}"
    val joints = state.handJoints
    return when {
        joints[HandJointType.THUMB_TIP]?.translation == null -> "missing-thumb"
        joints[HandJointType.INDEX_TIP]?.translation == null -> "missing-index"
        joints[HandJointType.MIDDLE_TIP]?.translation == null -> "missing-middle"
        else -> "missing-palm-and-wrist"
    }
}

/** Sample on the SDK publisher and poll only when it stops emitting. */
internal fun CoroutineScope.captureWorkspacePinches(
    sampledHands: AtomicReference<List<Pair<String, Hand>>>,
    pinchFrames: PinchFrameBuffer,
) =
    launch(Dispatchers.Default) {
        val observers = mutableMapOf<String, Pair<Hand, Job>>()
        val flowFrames = AtomicInteger()
        var polledFrames = 0
        var captureStatsAt = SystemClock.uptimeMillis()
        val observedAt = mutableMapOf<String, AtomicLong>()
        val captureAvailability = mutableMapOf<String, Boolean>()
        fun offer(side: String, state: Hand.State, at: Long, source: String) {
            val sample = fingerSample(state)
            val available = sample != null
            val changed =
                synchronized(captureAvailability) {
                    captureAvailability.put(side, available) != available
                }
            if (changed)
                Log.i(
                    "FloatdeskPinch",
                    if (available) "capture available side=$side source=$source at=$at"
                    else
                        "capture unavailable side=$side source=$source reason=${unavailableReason(state)} at=$at",
                )
            pinchFrames.offerHand(side, sample, at, source)
            recordFingers(side, state, at, source)
        }
        while (isActive) {
            val sources = sampledHands.get()
            val active = sources.toMap()
            for (side in observers.keys.toList()) if (active[side] !== observers[side]?.first) {
                observers.remove(side)?.second?.cancel()
                observedAt.remove(side)
                synchronized(captureAvailability) { captureAvailability.remove(side) }
                pinchFrames.offerHand(side, null, SystemClock.uptimeMillis(), "hand-replaced")
            }
            for ((side, hand) in sources) {
                if (side !in observers) {
                    val received = AtomicLong(0)
                    observedAt[side] = received
                    // Copy only joint scalars here; never mutate scene/UI on the publisher thread.
                    val job =
                        launch(Dispatchers.Unconfined) {
                            hand.state.collect { state ->
                                if (
                                    sampledHands.get().any {
                                        it.first == side && it.second === hand
                                    }
                                ) {
                                    val now = SystemClock.uptimeMillis()
                                    received.set(now)
                                    flowFrames.incrementAndGet()
                                    offer(side, state, now, "sdk")
                                }
                            }
                        }
                    observers[side] = hand to job
                }
                val received = observedAt.getValue(side)
                val before = received.get()
                if (SystemClock.uptimeMillis() - before > 30) {
                    // Some SDK runtimes mutate their joint buffer without a flow emission.
                    val state = hand.state.value
                    if (received.get() == before && state === hand.state.value) {
                        polledFrames++
                        offer(side, state, SystemClock.uptimeMillis(), "poll")
                    }
                }
            }
            val now = SystemClock.uptimeMillis()
            if (now - captureStatsAt >= 5000) {
                if (sources.isNotEmpty())
                    Log.i(
                        "Floatdesk",
                        "pinch capture sdkFrames=${flowFrames.getAndSet(0)} fallbackFrames=$polledFrames windowMs=${now-captureStatsAt}",
                    )
                else flowFrames.set(0)
                polledFrames = 0
                captureStatsAt = now
            }
            delay(if (sources.isEmpty()) 100 else 5)
        }
    }
