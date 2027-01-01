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
        val pictures = pictures()
        val segments =
            pictures
                .map { (key, _, rect) -> wire(key, rect) }
                .fold(floatArrayOf()) { all, next -> all + next }
        val typing = connection.typingLabel(now)
        val typed = typing?.let { pictures.firstOrNull { connection.typingWindow == it.pane?.id } }
        val overlay =
            VideoAim(
                segments,
                opacity = .85f,
                colors = FloatArray(segments.size / 4 * 3) { listOf(.6f, .85f, 1f)[it % 3] },
                keyLabel = typed?.let { VideoKeyLabel(typing, it.rect) },
                cursorGlow = pictures.firstNotNullOfOrNull(::cursorGlow),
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

    /** One window on the surface: its pane, and its place [rect] in the output. */
    private data class Picture(val key: String?, val pane: MagnifiedWindow?, val rect: FocusRect)

    /** The pane's only picture, or every menu on a popup sheet. */
    private fun pictures(): List<Picture> {
        val rect = paneVideoContentRect(canvas.target, canvas.base, request.showFrame)
        val sheet =
            request.sheet ?: return listOf(Picture(request.topologyKey, resources.rendered, rect))
        val area = sheet.presentedArea ?: return emptyList()
        return resources.stream?.presentedFrame()?.popups.orEmpty().mapNotNull { window ->
            val pane = sheet.presented.firstOrNull { it.geometry.id == window.id }
            pane?.let { Picture(it.key, it.geometry, popupOutputRect(area.place(window), rect)) }
        }
    }

    /** The lines of the cursor map on a picture, in coordinates of the output. */
    private fun wire(key: String?, rect: FocusRect): FloatArray {
        val values = connection.cursorWires[key] ?: return floatArrayOf()
        return FloatArray(values.size) { i ->
            if (i % 2 == 0) rect.left + values[i] * (rect.right - rect.left)
            else rect.top + values[i] * (rect.bottom - rect.top)
        }
    }

    /** The glow around the cursor while it is on a picture, sized for the distance to the eye. */
    private fun cursorGlow(picture: Picture): VideoCursorGlow? {
        val pane = picture.pane ?: return null
        val content = picture.rect
        val uv = cursorUv(picture.key) ?: return null
        val head = request.viewer.get() ?: return null
        val range = distance(magnifierCursorPoint(pane, uv.first, uv.second), head.position)
        return videoCursorGlow(uv, content, pane.width, pane.height, range)
    }

    /** The cursor in the UV of the image that is presented, or null when it is elsewhere. */
    private fun cursorUv(key: String?): Pair<Float, Float>? {
        val location = connection.cursorLocation?.takeIf { it.key == key } ?: return null
        val source = request.submittedSurfaces.pane(key ?: "")?.source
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
