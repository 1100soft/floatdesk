package dev.floatdesk.client.input

import dev.floatdesk.client.desktop.pointerWorldPoint
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.manipulation.foregroundGuidePoint
import dev.floatdesk.client.manipulation.visibleGrabContact
import dev.floatdesk.client.manipulation.visiblePaneBeamContact
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.MagnifierContacts
import dev.floatdesk.client.pane.surfaceRayDistance
import dev.floatdesk.client.surface.SubmittedDesktop
import dev.floatdesk.client.surface.distance

/** Resolve the visible aiming beam on the current submitted geometry. */
internal fun workspaceAimRays(
    show: Boolean,
    inToolbar: Boolean,
    contactsNow: Map<String, PointerTarget>,
    grips: Map<String, FloatArray>,
    magnifierHands: MagnifierContacts,
    visibleMagnifiers: List<Pair<String, MagnifiedWindow>>,
    desktopSubmissions: Map<Int, SubmittedDesktop>,
    submittedReference: MagnifiedWindow?,
    heldDragContact: PointerTarget?,
    heldAimSide: String?,
    heldBeamContact: FloatArray?,
    dragHand: String?,
    unit: Float,
    desktopRange: Float?,
    departed: (String) -> Boolean,
): Map<String, Pair<FloatArray, FloatArray>> {
    val aimingHands =
        if (show) (contactsNow.keys + magnifierHands.keys + listOfNotNull(heldAimSide, dragHand))
        else emptySet()
    val eye = grips["VIEWER"] ?: grips["HEAD"]
    val desktop = desktopSubmissions[0]
    return aimingHands
        .mapNotNull { side ->
            val origin = grips[side] ?: return@mapNotNull null
            val key = magnifierHands.paneKey(side)
            val pane = visibleMagnifiers.firstOrNull { it.first == key }?.second
            val contact =
                if (side == dragHand) {
                    val ref = submittedReference ?: return@mapNotNull null
                    val hit = heldDragContact ?: return@mapNotNull null
                    val bounded = hit.copy(u = hit.u.coerceIn(0f, 1f), v = hit.v.coerceIn(0f, 1f))
                    transformPoint(
                        ref.pose,
                        pointerSurfacePoint(bounded, ref.width, ref.height, ref.mesh),
                    )
                } else if (side == heldAimSide) {
                    heldBeamContact ?: return@mapNotNull null
                } else if (pane != null) {
                    magnifierHands.beamContact(side) ?: return@mapNotNull null
                } else {
                    val hit = contactsNow[side] ?: return@mapNotNull null
                    if (inToolbar && departed(side)) return@mapNotNull null
                    desktopSubmissions[hit.monitor]?.pointerWorldPoint(hit)
                        ?: return@mapNotNull null
                }
            if (pane != null && side != heldAimSide && side != dragHand) {
                val desktopDepth =
                    if (
                        eye != null &&
                            desktop != null &&
                            (desktopRange == null || distance(contact, eye) > desktopRange)
                    )
                        surfaceRayDistance(
                            desktop.pose,
                            desktop.width,
                            desktop.height,
                            desktop.mesh,
                            eye,
                            subtract(contact, eye),
                        )
                    else null
                side to (origin to visiblePaneBeamContact(contact, eye, unit, desktopDepth))
            } else {
                val endpoint = visibleGrabContact(contact, eye, unit)
                side to
                    (foregroundGuidePoint(origin, eye, unit, desktopRange) to
                        foregroundGuidePoint(endpoint, eye, unit, desktopRange))
            }
        }
        .toMap()
}
