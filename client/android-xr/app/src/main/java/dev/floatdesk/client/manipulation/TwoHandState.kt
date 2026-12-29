package dev.floatdesk.client.manipulation

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.xr.compose.subspace.layout.SpatialInputEvent
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.PixelDensity
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.eventMeters
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.workspace.MonitorPlacement

/** How long both hands may appear open before a grab ends. */
private const val TWO_HAND_PINCH_RELEASE_GRACE_MS = 120L

/** How long a needed hand may be untracked before a grab is cancelled. */
private const val HAND_SAMPLE_TIMEOUT_MS = 120L

/** An open pinch this soon after a contact or a lock is not a release yet. */
private const val PINCH_SETTLE_MS = 100L

/** Hands closer than this, in physical meters, no longer define a direction. */
private const val MIN_HELD_HAND_SPAN_M = .06f

/** A hand that moves further than this between two samples, in physical meters, was mistracked. */
private const val MAX_HAND_JUMP_M = .25f

/** Shortest time between two log lines about the movement of a held surface. */
private const val ADVANCE_TRACE_INTERVAL_MS = 250L

/** Shortest time between two log lines about the same rejected pair. */
private const val PAIR_REJECT_TRACE_INTERVAL_MS = 500L

private val GRAB_SIDES = listOf("LEFT", "RIGHT")

/**
 * A surface held between the hands, with a fixed similarity mapping to the real one.
 *
 * Each hand contributes one contact on the surface. With both contacts the pair locks ([engaged]),
 * and from then on the movement of the hands moves, turns and scales the surface so that the two
 * contacts follow them. Opening the pinches ends the grab. After a cancelled grab both hands have
 * to open before a new one can start.
 *
 * Main thread only. Contacts are in the space of the surface and the hands in the space of the
 * workspace root.
 */
internal class TwoHandState {
    /** True while a pair is locked. This is Compose state, because panels react to it. */
    var engaged by mutableStateOf(false)
        private set

    var guide: GrabGuide? = null
        private set

    /** The mesh the contacts were taken on. It stays the same for the whole grab. */
    var frozenMesh: MonitorMesh? = null
        private set

    val busy
        get() = contacts.isNotEmpty() || engaged

    val blocksNative
        get() = busy // Rearming the two-point gesture must not disable the handles.

    /** Contacts on the surface, by side. */
    private val contacts = mutableMapOf<String, FloatArray>()

    private var base: MonitorPlacement? = null
    private var last: MonitorPlacement? = null
    private var mapping: GrabMapping? = null

    /** Sides seen open since [needsRelease] was set. */
    private val released = mutableSetOf<String>()
    private var needsRelease = false
    private var openSince: Long? = null

    /** Time of the first contact, and after the lock the time of the lock. */
    private var began = 0L
    private var lastSeen = 0L

    private var previousLeft: FloatArray? = null
    private var previousRight: FloatArray? = null
    private var filteredLeft: FloatArray? = null
    private var filteredRight: FloatArray? = null
    private var filteredAt = 0L

    private var lastAcquisitionState: String? = null
    private var lastAdvanceTraceAt = 0L
    private var lastPairReject: String? = null
    private var lastPairRejectAt = 0L

    /** Log why a pair is or is not ready to lock, once for each change of [state]. */
    fun traceAcquisition(monitor: Int, now: Long, state: String, details: String) {
        if (lastAcquisitionState == state) return
        lastAcquisitionState = state
        Log.i("FloatdeskGrab", "pair readiness monitor=$monitor sampleAt=$now $state $details")
    }

    /** End the grab. Both hands have to open before the next one. */
    fun cancel(reason: String = "external") {
        if (busy)
            Log.i(
                "FloatdeskGrab",
                "pair cancelled reason=$reason engaged=$engaged hands=${contacts.keys.sorted()} " +
                    "sampleAt=$lastSeen heldSides=${heldSideSummary()} rearm=$needsRelease",
            )
        dropGrab()
        needsRelease = true
        released.clear()
        openSince = null
    }

    /** The last placement of the current or the previous grab. */
    fun lastPlacement(): MonitorPlacement? = last

    private fun heldSideSummary() = GRAB_SIDES.filter { it in contacts }.joinToString(",")

    private fun dropGrab() {
        contacts.clear()
        engaged = false
        base = null
        guide = null
        frozenMesh = null
    }

    private fun rearm(tracking: GrabTracking) {
        if (!needsRelease) return
        for (side in GRAB_SIDES) if (tracking.points[side] != null && side !in tracking.pinched)
            released.add(side)
        if (released.size == 2) {
            needsRelease = false
            released.clear()
        }
    }

    /**
     * Handle one native input event on the surface. A DOWN adds a contact, and UP or CANCEL may end
     * the grab. Returns the final placement when this event ended a locked grab.
     *
     * With [planarInput] the hit is on the flat plane of the surface although it is drawn on
     * [mesh]. [selectedHit] replaces the hit of the event when the pointer already chose a point.
     */
    fun onEvent(
        event: SpatialInputEvent,
        current: MonitorPlacement,
        density: PixelDensity,
        tracking: GrabTracking,
        mesh: MonitorMesh? = null,
        planarInput: Boolean = false,
        selectedHit: FloatArray? = null,
    ): MonitorPlacement? {
        val side = event.pointerType.toString()
        rearm(tracking)
        // Some runtimes end a two-hand sequence with DEFAULT, not LEFT/RIGHT.
        if (event.action == InputEvent.Action.UP || event.action == InputEvent.Action.CANCEL)
            return onNativeRelease(event, side, tracking)
        // Only fresh DOWN hits select pixels. MOVE can never turn a rejected/pending pair into a
        // grab.
        if (event.action != InputEvent.Action.DOWN || side !in GRAB_SIDES) return null
        val reject = downRejection(side, tracking)
        if (reject != null) {
            Log.i(
                "FloatdeskGrab",
                "native down rejected reason=$reject side=$side eventTime=${event.timestamp} " +
                    "sampleAt=${tracking.nowMs} pinch=${side in tracking.pinched} tracked=${side in tracking.points}",
            )
            return null
        }
        val local =
            contactOf(event, side, current, density, tracking, mesh, planarInput, selectedHit)
                ?: return null
        Log.i(
            "FloatdeskGrab",
            "native down accepted side=$side eventTime=${event.timestamp} sampleAt=${tracking.nowMs} " +
                "selectedHit=${selectedHit!=null} local=${local.contentToString()} pinch=${side in tracking.pinched}",
        )
        acquire(side, local, current, tracking, mesh)
        return null
    }

    /** Native surface rebuilds and SDK pinch thresholds are not physical releases. */
    private fun onNativeRelease(
        event: SpatialInputEvent,
        side: String,
        tracking: GrabTracking,
    ): MonitorPlacement? {
        if (!busy) return null
        if (GRAB_SIDES.all { it in tracking.pinched }) {
            Log.i(
                "FloatdeskGrab",
                "native release ignored reason=pinches-still-closed action=${event.action} " +
                    "side=$side eventTime=${event.timestamp} sampleAt=${tracking.nowMs} engaged=$engaged",
            )
            return null
        }
        if (event.action == InputEvent.Action.UP && engaged) {
            if (openSince == null) openSince = tracking.nowMs
            Log.i(
                "FloatdeskGrab",
                "native release deferred reason=two-hand-pinch-grace side=$side " +
                    "eventTime=${event.timestamp} sampleAt=${tracking.nowMs} graceMs=$TWO_HAND_PINCH_RELEASE_GRACE_MS",
            )
            return null
        }
        val result = if (engaged) last else null
        if (!needsRelease) cancel("native-${event.action.toString().lowercase()}") else dropGrab()
        if (side in GRAB_SIDES) released.add(side) else released.addAll(GRAB_SIDES)
        if (released.size == 2) needsRelease = false
        Log.i(
            "FloatdeskGrab",
            "native release action=${event.action} side=$side eventTime=${event.timestamp} " +
                "sampleAt=${tracking.nowMs} engagedBefore=${result!=null} result=${result!=null} rearm=$needsRelease",
        )
        return result
    }

    private fun downRejection(side: String, tracking: GrabTracking): String? =
        when {
            needsRelease -> "awaiting-open-rearm"
            engaged -> "already-engaged"
            tracking.points[side] == null -> "missing-tracked-point"
            side !in tracking.pinched -> "pinch-not-confirmed"
            else -> null
        }

    /** The point on the surface that a DOWN selects, or null when it is not on the surface. */
    private fun contactOf(
        event: SpatialInputEvent,
        side: String,
        current: MonitorPlacement,
        density: PixelDensity,
        tracking: GrabTracking,
        mesh: MonitorMesh?,
        planarInput: Boolean,
        selectedHit: FloatArray?,
    ): FloatArray? {
        val hit = selectedHit ?: event.hitPosition?.let { eventMeters(it, density) }
        if (hit == null) {
            Log.i(
                "FloatdeskGrab",
                "native down rejected reason=missing-hit side=$side eventTime=${event.timestamp} sampleAt=${tracking.nowMs}",
            )
            return null
        }
        val flat = if (mesh != null && !planarInput) mesh.unproject(hit) else hit
        if (flat == null) {
            Log.i(
                "FloatdeskGrab",
                "native down rejected reason=mesh-unproject side=$side eventTime=${event.timestamp} sampleAt=${tracking.nowMs}",
            )
            return null
        }
        val local = if (mesh != null && planarInput) mesh.project(flat) else hit
        if (
            kotlin.math.abs(flat[0]) > current.physicalWidthM * 0.5f + 0.001f ||
                kotlin.math.abs(flat[1]) > current.physicalHeightM * 0.5f + 0.001f
        ) {
            Log.i(
                "FloatdeskGrab",
                "native down rejected reason=outside-monitor side=$side eventTime=${event.timestamp} " +
                    "sampleAt=${tracking.nowMs} local=${flat.contentToString()} size=${current.physicalWidthM}x${current.physicalHeightM}",
            )
            return null
        }
        if (mesh == null) local[2] = 0f
        return local
    }

    /**
     * Add the contact of one hand and lock the pair when both are there.
     *
     * Joint-confirmed pinches can acquire the already validated preview contacts even when the
     * runtime misses a native DOWN for one hand.
     */
    fun acquire(
        side: String,
        local: FloatArray,
        current: MonitorPlacement,
        tracking: GrabTracking,
        mesh: MonitorMesh?,
    ) {
        rearm(tracking)
        if (needsRelease || engaged || tracking.points[side] == null || side !in tracking.pinched) {
            Log.i(
                "FloatdeskGrab",
                "contact rejected side=$side sampleAt=${tracking.nowMs} rearm=$needsRelease " +
                    "engaged=$engaged tracked=${side in tracking.points} pinch=${side in tracking.pinched}",
            )
            return
        }
        if (contacts.isEmpty()) {
            began = tracking.nowMs
            lastSeen = tracking.nowMs
            frozenMesh = mesh
            Log.i(
                "FloatdeskGrab",
                "contact accepted side=$side sampleAt=${tracking.nowMs} local=${local.contentToString()} mesh=${mesh!=null}",
            )
        }
        contacts[side] = local
        if (contacts.size == 2) lockPair(current, tracking, mesh)
    }

    private fun lockPair(
        current: MonitorPlacement,
        tracking: GrabTracking,
        mesh: MonitorMesh?,
    ) {
        val left = tracking.points["LEFT"]
        val right = tracking.points["RIGHT"]
        if (left == null || right == null) {
            cancel("second-hand-tracking-missing")
            return
        }
        val leftLocal = contacts.getValue("LEFT")
        val rightLocal = contacts.getValue("RIGHT")
        val locked = grabMapping(current, leftLocal, rightLocal, tracking, mesh)
        if (locked == null) {
            tracePairRejection(current, tracking, mesh)
            forgetPair()
            return
        }
        val acquisitionWaitMs = (tracking.nowMs - began).coerceAtLeast(0L)
        lastPairReject = null
        mapping = locked
        filteredLeft = locked.handLeft
        filteredRight = locked.handRight
        filteredAt = tracking.nowMs
        previousLeft = left.copyOf()
        previousRight = right.copyOf()
        base = current
        last = current
        engaged = true
        began = tracking.nowMs
        lastSeen = tracking.nowMs
        openSince = null
        publishGuide(current, tracking)
        Log.i(
            "FloatdeskGrab",
            "pair locked sampleAt=${tracking.nowMs} waitMs=$acquisitionWaitMs sides=${contacts.keys.sorted()} gain=${locked.gain} " +
                "handSpanMm=${distance(left,right)/tracking.unitsPerMeter*1000} localSpanMm=${distance(leftLocal,rightLocal)*1000}",
        )
    }

    private fun tracePairRejection(
        current: MonitorPlacement,
        tracking: GrabTracking,
        mesh: MonitorMesh?,
    ) {
        val leftLocal = contacts.getValue("LEFT")
        val rightLocal = contacts.getValue("RIGHT")
        val separated = grabContactsSeparated(current, leftLocal, rightLocal, tracking, mesh)
        val reason = if (!separated) "visual-contact-separation" else "hand-span-too-small"
        if (
            lastPairReject == reason &&
                tracking.nowMs - lastPairRejectAt < PAIR_REJECT_TRACE_INTERVAL_MS
        )
            return
        lastPairReject = reason
        lastPairRejectAt = tracking.nowMs
        val handSpan = distance(tracking.points.getValue("LEFT"), tracking.points.getValue("RIGHT"))
        Log.i(
            "FloatdeskGrab",
            "pair rejected reason=$reason sampleAt=${tracking.nowMs} handSpanMm=${handSpan/tracking.unitsPerMeter*1000} " +
                "localSpanMm=${distance(leftLocal,rightLocal)*1000} separated=$separated retry=held-pinch",
        )
    }

    /**
     * A poor first pair sample is retryable while the same pinches remain held. Requiring a full
     * open/reclose cycle made the preview appear stalled.
     */
    private fun forgetPair() {
        dropGrab()
        last = null
        needsRelease = false
        released.clear()
        openSince = null
    }

    /**
     * Move the held surface with the hands of this frame. Returns its new placement, or null when
     * it did not move or the grab ended. [lastPlacement] then still has the final placement.
     *
     * [smoothingMs] is the time constant of a low-pass filter on the hands. Zero turns it off.
     */
    fun advance(
        tracking: GrabTracking,
        current: MonitorPlacement,
        smoothingMs: Float = 0f,
    ): MonitorPlacement? {
        rearm(tracking)
        if (!busy || !stillHeld(tracking)) return null
        val left = tracking.points["LEFT"]
        val right = tracking.points["RIGHT"]
        if (!engaged || left == null || right == null) return null
        val broken = brokenPair(left, right, tracking.unitsPerMeter)
        if (broken != null) {
            cancel(broken)
            return null
        }
        previousLeft = left.copyOf()
        previousRight = right.copyOf()
        val alpha = smoothingAlpha(tracking.nowMs, smoothingMs)
        val stableLeft = smooth(filteredLeft, left, alpha)
        val stableRight = smooth(filteredRight, right, alpha)
        filteredLeft = stableLeft
        filteredRight = stableRight
        filteredAt = tracking.nowMs
        val original = base ?: return null
        val held = mapping ?: return null
        val result =
            placeGrabbed(
                contacts.getValue("LEFT"),
                contacts.getValue("RIGHT"),
                held.leftTarget(stableLeft),
                held.rightTarget(stableRight),
                original.pose.rotation,
                original.physicalWidthM,
                original.physicalHeightM,
                current,
            )
        traceAdvance(held, stableLeft, stableRight, result, tracking)
        if (result != null) {
            last = result
            publishGuide(result, tracking)
        }
        return result
    }

    /**
     * True when every needed hand is tracked and closed in this frame. A hand that stays missing or
     * open for too long cancels the grab.
     */
    private fun stillHeld(tracking: GrabTracking): Boolean {
        // A delayed render/input tick is not tracking loss when both fresh samples
        // are present. Missing samples time out below; position jumps still cancel.
        val required = if (engaged) GRAB_SIDES else contacts.keys.toList()
        if (required.any { tracking.points[it] == null }) {
            if (tracking.nowMs - lastSeen >= HAND_SAMPLE_TIMEOUT_MS)
                cancel("tracking-sample-timeout-required=${required.sorted()}")
            return false // Never move using a mixture of fresh and stale hands.
        }
        lastSeen = tracking.nowMs
        if (tracking.nowMs - began >= PINCH_SETTLE_MS && required.any { it !in tracking.pinched }) {
            val opened = openSince
            if (opened == null) openSince = tracking.nowMs
            else if (tracking.nowMs - opened >= TWO_HAND_PINCH_RELEASE_GRACE_MS)
                cancel(
                    "pinch-opened-sides=${required.filter{it !in tracking.pinched}.sorted()} graceMs=$TWO_HAND_PINCH_RELEASE_GRACE_MS"
                )
            return false
        }
        openSince = null
        return true
    }

    /** Why these hand samples cannot belong to the held pair, or null when they can. */
    private fun brokenPair(left: FloatArray, right: FloatArray, unitsPerMeter: Float): String? {
        fun jumped(previous: FloatArray?, now: FloatArray) =
            previous != null && distance(previous, now) > MAX_HAND_JUMP_M * unitsPerMeter
        return when {
            distance(left, right) < MIN_HELD_HAND_SPAN_M * unitsPerMeter -> "hands-too-close"
            jumped(previousLeft, left) || jumped(previousRight, right) -> "hand-pose-discontinuity"
            else -> null
        }
    }

    /** The share of the new sample in the filtered one. */
    private fun smoothingAlpha(now: Long, smoothingMs: Float): Float =
        if (smoothingMs <= 0f) 1f
        else 1f - kotlin.math.exp(-(now - filteredAt).coerceIn(1L, 100L) / smoothingMs)

    private fun smooth(previous: FloatArray?, now: FloatArray, alpha: Float) =
        if (previous == null || alpha >= 1f) now
        else FloatArray(3) { previous[it] + alpha * (now[it] - previous[it]) }

    private fun traceAdvance(
        held: GrabMapping,
        left: FloatArray,
        right: FloatArray,
        result: MonitorPlacement?,
        tracking: GrabTracking,
    ) {
        if (tracking.nowMs - lastAdvanceTraceAt < ADVANCE_TRACE_INTERVAL_MS) return
        lastAdvanceTraceAt = tracking.nowMs
        val scale = 1000f / tracking.unitsPerMeter.coerceAtLeast(.0001f)
        Log.i(
            "FloatdeskGrab",
            "pair advance sampleAt=${tracking.nowMs} " +
                "leftDeltaMm=${distance(held.handLeft,left)*scale} rightDeltaMm=${distance(held.handRight,right)*scale} " +
                "handSpanMm=${distance(left,right)*scale} " +
                "output=${result!=null} pose=${result?.pose?.position?.contentToString()} " +
                "rotation=${result?.pose?.rotation?.contentToString()} size=${result?.physicalWidthM}x${result?.physicalHeightM}",
        )
    }

    /**
     * Display the projected result without changing the rigid hand-to-monitor control transform.
     */
    fun displayGuide(current: MonitorPlacement, mesh: MonitorMesh?): GrabGuide? {
        val original = base ?: return guide
        val existing = guide ?: return null
        val held = mapping ?: return existing
        if (!engaged || mesh == null) return existing
        val points = GRAB_SIDES.map { side ->
            val local = contacts.getValue(side)
            val flat = frozenMesh?.unproject(local) ?: local
            val projected =
                mesh.project(
                    floatArrayOf(
                        flat[0] / original.physicalWidthM * mesh.width,
                        flat[1] / original.physicalHeightM * mesh.height,
                        0f,
                    ),
                    onTriangles = true,
                )
            transformPoint(current.pose, projected)
        }
        val outline = mesh.outline.map { held.miniature(transformPoint(current.pose, it)) }
        return existing.copy(contacts = points, outline = outline)
    }

    private fun publishGuide(current: MonitorPlacement, tracking: GrabTracking) {
        val original = base ?: return
        val held = mapping ?: return
        val scale = current.physicalWidthM / original.physicalWidthM
        val points = GRAB_SIDES.map { transformPoint(current.pose, contacts.getValue(it), scale) }
        val outline =
            frozenMesh?.outline?.map { held.miniature(transformPoint(current.pose, it, scale)) }
        val corners =
            surfaceCorners(current).map { held.miniature(transformPoint(current.pose, it)) }
        guide =
            GrabGuide(
                corners,
                points,
                points.map(held::miniature),
                tracking.unitsPerMeter,
                tracking.points["HEAD"]?.copyOf(),
                outline ?: corners,
            )
    }
}
