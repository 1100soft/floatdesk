package dev.floatdesk.client.pane

import dev.floatdesk.client.cursor.VideoCursorGlow
import dev.floatdesk.client.cursor.cursorSourceUv
import dev.floatdesk.client.cursor.videoCursorGlow
import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.media.VideoAim
import dev.floatdesk.client.media.VideoKeyLabel
import java.util.concurrent.atomic.AtomicReference

/** Ink is drawn into the video, so it is updated at most this often. */
private const val InkIntervalMs = 32

/**
 * What is drawn over a pane's image: the remote cursor, its glow, cursor-map wires and typed keys.
 */
internal class PaneInk(
    private val request: PaneRequest,
    private val live: PaneLive,
    private val canvas: PaneCanvas,
) {
    private val resources = request.resources
    private val connection = request.connection
    private var inkAt = Long.MIN_VALUE

    /** The ink of a mirrored desktop, read by the renderer thread. */
    val mirror = AtomicReference(VideoAim())

    /** Draw the current ink when it is due. [now] is uptime in milliseconds. */
    fun update(now: Long) {
        if (inkAt != Long.MIN_VALUE && now - inkAt < InkIntervalMs) return
        inkAt = now
        val rect = paneVideoContentRect(canvas.target, canvas.base, request.showFrame)
        fun surfaceCoordinates(values: FloatArray) =
            FloatArray(values.size) { i ->
                if (i % 2 == 0) rect.left + values[i] * (rect.right - rect.left)
                else rect.top + values[i] * (rect.bottom - rect.top)
            }
        val wire = connection.cursorWires[request.topologyKey]
        val pane = resources.rendered
        val segments = surfaceCoordinates(wire ?: floatArrayOf())
        val keyLabel = connection.typingLabel(now)?.takeIf { connection.typingWindow == pane?.id }
        val overlay =
            VideoAim(
                segments,
                opacity = .85f,
                colors = FloatArray(segments.size / 4 * 3) { listOf(.6f, .85f, 1f)[it % 3] },
                keyLabel =
                    if (keyLabel != null && pane != null) VideoKeyLabel(keyLabel, rect) else null,
                cursorGlow = pane?.let { cursorGlow(it, rect) },
            )
        resources.stream?.overlay(overlay)
        if (request.desktopMirror) {
            val focus = live.mirrorOverlay?.invoke()
            mirror.set(
                if (focus == null) overlay
                else
                    overlay.copy(
                        segments = overlay.segments + focus.segments,
                        colors = overlay.colors + focus.colors,
                    )
            )
        }
    }

    /** The glow around the cursor while it is on this pane, sized for the distance to the eye. */
    private fun cursorGlow(pane: MagnifiedWindow, content: FocusRect): VideoCursorGlow? {
        val uv = cursorUv() ?: return null
        val head = request.viewer.get() ?: return null
        val range = distance(magnifierCursorPoint(pane, uv.first, uv.second), head.position)
        return videoCursorGlow(uv, content, pane.width, pane.height, range)
    }

    /** The cursor in the UV of the image that is presented, or null when it is elsewhere. */
    private fun cursorUv(): Pair<Float, Float>? {
        val location =
            connection.cursorLocation?.takeIf { it.key == request.topologyKey } ?: return null
        val source = request.submittedSurfaces.pane(request.topologyKey ?: "")?.source
        if (source != null)
            return cursorSourceUv(
                location,
                source.left,
                source.top,
                source.right - source.left,
                source.bottom - source.top,
            )
        if (!request.desktopMirror) return null
        val bounds = connection.workspaceInfo.value?.bounds() ?: return null
        return cursorSourceUv(
                location,
                bounds[0].toFloat(),
                bounds[1].toFloat(),
                bounds[2].toFloat(),
                bounds[3].toFloat(),
            )
            ?.let { connection.presentation().extendedDisplayPoint(it.first, it.second) }
    }
}
