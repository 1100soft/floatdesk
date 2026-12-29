package dev.floatdesk.client.desktop

import dev.floatdesk.client.cursor.CursorLocation
import dev.floatdesk.client.cursor.cursorSourceUv
import dev.floatdesk.client.cursor.videoCursorGlow
import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.input.FocusHover
import dev.floatdesk.client.input.PointerTarget
import dev.floatdesk.client.input.WindowMove
import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.media.VideoAim
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.pane.PaneKeys
import dev.floatdesk.client.surface.SubmittedDesktop
import dev.floatdesk.client.surface.distance
import dev.floatdesk.client.workspace.Pose

/**
 * What is drawn into the video of the reference pane: the dragged window with its destination, or
 * the targets under the hands.
 */
internal fun referenceVideoAim(
    enabled: Boolean,
    contacts: Map<String, PointerTarget>,
    hover: Map<String, FocusHover>,
    mapping: ScreenPresentation?,
    dragSource: DesktopWindow? = null,
    dragTarget: WindowMove? = null,
): VideoAim {
    if (!enabled || mapping == null) return VideoAim()
    if (dragSource != null) return referenceDragOutlines(dragSource, dragTarget, mapping)
    val targets =
        hover
            .filterKeys { contacts[it]?.spaceKey == PaneKeys.Reference }
            .values
            .flatMap { listOfNotNull(it.screen, it.window) }
            .distinct()
    return focusOutlines(targets, mapping)
}

/**
 * What is drawn into the video of one desktop: the typed key, the [wires] to other panes and the
 * cursor glow. Only the first desktop has them. [wires] are line segments in image coordinates from
 * 0 to 1.
 */
internal fun desktopVideoAim(
    index: Int,
    pixelWidth: Int,
    desktop: SubmittedDesktop?,
    keyLabel: String?,
    typingWindow: DesktopWindow?,
    wires: FloatArray?,
    location: CursorLocation?,
    viewer: Pose?,
): VideoAim {
    val segments = ArrayList<Float>()
    val colors = ArrayList<Float>()
    val keyCue =
        if (index == 0 && keyLabel != null && typingWindow != null)
            desktop?.sourceMapping?.let { desktopTypingLabel(keyLabel, typingWindow, it) }
        else null
    if (index == 0 && wires != null) {
        segments.addAll(wires.toList())
        repeat(wires.size / 4) { colors.addAll(listOf(.6f, .85f, 1f)) }
    }
    val glow =
        location
            ?.takeIf { index == 0 && it.key == "desktop" }
            ?.let { cursor ->
                val submitted = desktop ?: return@let null
                val presented = submitted.sourceMapping ?: return@let null
                val bounds = presented.sourceBounds ?: return@let null
                val source =
                    cursorSourceUv(
                        cursor,
                        bounds.left,
                        bounds.top,
                        bounds.right - bounds.left,
                        bounds.bottom - bounds.top,
                    ) ?: return@let null
                val uv =
                    presented.extendedDisplayPoint(source.first, source.second) ?: return@let null
                val head = viewer ?: return@let null
                val hit = PointerTarget(index, uv.first, uv.second, FloatArray(3))
                val point = submitted.pointerWorldPoint(hit)
                videoCursorGlow(
                    uv,
                    FocusRect(0f, 0f, 1f, 1f),
                    submitted.width,
                    submitted.height,
                    distance(point, head.position),
                )
            }
    return VideoAim(
        segments.toFloatArray(),
        floatArrayOf(),
        maxOf(2f, pixelWidth * .001f),
        .85f,
        colors.toFloatArray(),
        keyCue,
        glow,
    )
}
