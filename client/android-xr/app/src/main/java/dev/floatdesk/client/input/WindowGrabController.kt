package dev.floatdesk.client.input

import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WorkspaceInfo
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Shared saved pinch policy for dragging desktop windows; menus open on hover, not on a held pinch.
 */
internal class WindowGrabController(private val thresholds: () -> PinchThresholds) {
    private data class Hold(
        val side: String,
        val aimSide: String,
        val window: DesktopWindow,
        val u: Float,
        val v: Float,
        val at: Long,
        val layout: WorkspaceInfo,
        var outsideAt: Long? = null,
        var leftTapSlop: Boolean = false,
        var moved: Boolean = false,
        var candidate: WindowMove? = null,
    )

    private var hold: Hold? = null
    private val closed = mutableMapOf<String, Boolean>()
    private val pending = mutableMapOf<String, Long>()

    fun cancel() {
        hold = null
        pending.clear()
    }

    val engaged
        get() = hold != null

    val source
        get() = hold?.window

    val aimSide
        get() = hold?.aimSide

    val handSide
        get() = hold?.side

    val preview
        get() = hold?.candidate

    fun update(
        now: Long,
        enabled: Boolean,
        blocked: Boolean,
        samples: Map<String, FingerPinch>,
        hover: Map<String, FocusHover>,
        info: WorkspaceInfo?,
        dragPoint: Pair<Float, Float>? = null,
        grid: Pair<Int, Int> = 0 to 0,
    ): WindowGrabUpdate {
        closed.keys.retainAll(samples.keys)
        val presses = samples.mapValues { (side, sample) ->
            val down = thresholds().indexClosed(side, sample.indexMetres)
            val before = closed.put(side, down) ?: down
            down && !before
        }
        if (!enabled || blocked || info == null) {
            hold = null
            pending.clear()
            return WindowGrabUpdate()
        }
        pending.keys.removeAll {
            closed[it] != true || now - (pending[it] ?: 0) > WindowInteractionPolicy.AimAcquireMs
        }
        presses.filterValues { it }.keys.forEach { pending[it] = now }
        val bounds = info.bounds() ?: return WindowGrabUpdate()
        hold?.let { h ->
            if (h.side !in samples) {
                hold = null
                return WindowGrabUpdate()
            }
            val wasMoving = h.moved
            val contact = dragPoint
            val released = closed[h.side] != true
            if (contact != null && !released) {
                val dx = ((contact.first - h.u) * bounds[2]).roundToInt()
                val dy = ((contact.second - h.v) * bounds[3]).roundToInt()
                val slop = minOf(bounds[2], bounds[3]) * WindowInteractionPolicy.SlopFraction
                if (abs(dx) > slop || abs(dy) > slop) {
                    h.leftTapSlop = true
                    if (h.outsideAt == null) h.outsideAt = now
                    if (now - h.outsideAt!! >= WindowInteractionPolicy.MotionConfirmMs)
                        h.moved = true
                } else h.outsideAt = null
                if (h.moved)
                    h.candidate =
                        constrainWindowMove(
                            snapWindowDrop(
                                h.window,
                                h.window.x + dx,
                                h.window.y + dy,
                                contact.first,
                                contact.second,
                                h.layout,
                                grid,
                            ),
                            h.window,
                            h.layout.screens,
                        )
            }
            if (released) {
                hold = null
                return WindowGrabUpdate(move = h.candidate, suppressFocus = h.leftTapSlop)
            }
            return WindowGrabUpdate(
                preview = h.candidate,
                suppressFocus = h.leftTapSlop,
                raiseWindowId = h.window.id.takeIf { h.moved && !wasMoving },
            )
        }
        for (side in pending.keys.toList()) {
            val aiming =
                hover[side]?.let { side to it }
                    ?: hover.entries.singleOrNull()?.let { it.key to it.value }
                    ?: continue
            val target = aiming.second.window ?: continue
            val window = info.windows.firstOrNull { it.id == target.windowId } ?: continue
            hold = Hold(side, aiming.first, window, target.contactU, target.contactV, now, info)
            pending.clear()
            break
        }
        return WindowGrabUpdate()
    }
}
