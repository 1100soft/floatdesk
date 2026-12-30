package dev.floatdesk.client.pane

import dev.floatdesk.client.input.PointerTarget
import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.surface.SubmittedSurfaces

/**
 * The desktop target of a contact at [uv] on the pane [key], both in fractions. [bounds] is the
 * host desktop in pixels: x, y, width and height. Null if the pane no longer shows [windowId].
 */
internal fun magnifierPointerTarget(
    uv: Pair<Float, Float>,
    windowId: Long?,
    key: String,
    submissions: SubmittedSurfaces,
    bounds: IntArray?,
    presentation: ScreenPresentation,
): PointerTarget? {
    val submission = submissions.pane(key)?.takeIf { it.geometry.id == windowId } ?: return null
    val source = submission.source ?: return null
    bounds ?: return null
    val sourceU = (source.left - bounds[0] + uv.first * (source.right - source.left)) / bounds[2]
    val sourceV = (source.top - bounds[1] + uv.second * (source.bottom - source.top)) / bounds[3]
    val mapped = presentation.extendedDisplayPoint(sourceU, sourceV) ?: uv
    return PointerTarget(
        0,
        mapped.first,
        mapped.second,
        FloatArray(3),
        spaceKey = key,
        sourcePoint = sourceU.coerceIn(0f, 1f) to sourceV.coerceIn(0f, 1f),
        paneUv = uv,
        targetWindowId = submission.childId,
        captureOwnerId = submission.ownerId,
    )
}

/**
 * The targets of all pane contacts by hand. The reference pane has window -1 and maps to the whole
 * desktop.
 */
internal fun magnifierHandTargets(
    contacts: MagnifierContacts,
    referencePresented: Boolean,
    target: (Pair<Float, Float>, Long?, String) -> PointerTarget?,
): Map<String, PointerTarget> =
    contacts
        .mapNotNull { (side, uv) ->
            val window = contacts.window(side)
            if (window == -1L)
                return@mapNotNull if (referencePresented)
                    side to PointerTarget(0, uv.first, uv.second, FloatArray(3), PaneKeys.Reference)
                else null
            val key = contacts.paneKey(side) ?: return@mapNotNull null
            target(uv, window, key)?.let { side to it }
        }
        .toMap()
