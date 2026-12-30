package dev.floatdesk.client.input

import dev.floatdesk.client.desktop.binocularDesktopTarget
import dev.floatdesk.client.desktop.desktopGazeDepth
import dev.floatdesk.client.desktop.gazePointerTarget
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.MagnifierContacts
import dev.floatdesk.client.pane.PaneKeys
import dev.floatdesk.client.pane.foregroundPaneGaze
import dev.floatdesk.client.pane.magnifierContentPoint
import dev.floatdesk.client.pane.magnifierCursorPoint
import dev.floatdesk.client.surface.SubmittedDesktop
import dev.floatdesk.client.surface.SubmittedSurfaces

/**
 * What the eyes look at in this frame.
 *
 * [desktopTarget] ignores panes, [rawTarget] respects them, and [pointerTarget] is also steadied
 * and only set while no hand aims. [paneGaze] is the pane in front, with the point on it and its
 * key.
 */
internal data class WorkspaceGazeFrame(
    val desktopTarget: PointerTarget?,
    val paneGaze: Triple<MagnifiedWindow, Pair<Float, Float>, String>?,
    val rawTarget: PointerTarget?,
    val pointerTarget: PointerTarget?,
    val toolbarGaze: Boolean,
    val desktopHitCount: Int,
)

/**
 * Find what both eyes look at, front to back: the window menu, panes, desktops. [eyeRays] are
 * origins and directions in the space of the workspace root. [systemGaze] is the target that the
 * system reports and serves when eye tracking gives none.
 */
internal fun workspaceGazeFrame(
    eyeRays: List<Pair<FloatArray, FloatArray>>,
    desktops: Map<Int, SubmittedDesktop>,
    panes: List<Pair<String, MagnifiedWindow>>,
    units: Float,
    reliable: Boolean,
    desktopEnabled: Boolean,
    nativeFocusGazeEnabled: Boolean,
    hudReading: Boolean,
    noHandContacts: Boolean,
    systemGaze: PointerTarget?,
    stabilizer: GazeStabilizer,
    now: Long,
    desktopPoint: (Int, Float, Float) -> Pair<Float, Float>?,
    magnifiedTarget: (Pair<Float, Float>, Long?, String) -> PointerTarget?,
    toolbarGaze: () -> Boolean,
): WorkspaceGazeFrame {
    val nativeFocusGaze =
        if (nativeFocusGazeEnabled && !hudReading) systemGaze?.takeIf { it.monitor in desktops }
        else null
    val desktopGazeHits = eyeRays.map { (origin, direction) ->
        gazePointerTarget(origin, direction, desktops)
    }
    val gazeTargets =
        if (reliable && desktopEnabled) desktopGazeHits.filterNotNull() else emptyList()
    val rawDesktopGazeTarget = binocularDesktopTarget(gazeTargets)
    val paneGaze =
        foregroundPaneGaze(panes, eyeRays, units) { i ->
            desktopGazeHits[i]
                ?.takeIf { desktopPoint(it.monitor, it.u, it.v) != null }
                ?.let { hit ->
                    desktopGazeDepth(eyeRays[i].first, hit, desktops.getValue(hit.monitor))
                }
        }
    // The toolbar is opaque to gaze, including when a desktop or magnifier is behind it.
    val overToolbar = toolbarGaze()
    val magnifierGaze =
        paneGaze
            ?.takeUnless { it.third == PaneKeys.Reference }
            ?.let { (window, uv, key) ->
                magnifiedTarget(magnifierContentPoint(window, uv), window.id, key)
            }
    val rawGazeTarget =
        if (overToolbar) null else if (paneGaze != null) magnifierGaze else rawDesktopGazeTarget
    val gazeTarget =
        if (noHandContacts && !hudReading)
            stabilizer.update(
                rawGazeTarget?.takeIf { desktopPoint(it.monitor, it.u, it.v) != null },
                now,
            )
        else {
            stabilizer.reset()
            null
        }
    return WorkspaceGazeFrame(
        rawDesktopGazeTarget,
        paneGaze,
        rawGazeTarget,
        gazeTarget ?: nativeFocusGaze?.takeUnless { paneGaze != null },
        overToolbar,
        gazeTargets.size,
    )
}

/**
 * Resolve Hand Mouse against submitted geometry, keeping the held contact's source identity.
 *
 * Only a hand that [mayMove], by side, moves the free cursor. Without one it stays where it is. A
 * held button or scroll goes on in any case.
 */
internal fun resolveWorkspaceMouseAim(
    aim: HandMouseAim,
    enabled: Boolean,
    held: Boolean,
    mode: PointerMode,
    heldTarget: PointerTarget?,
    hands: Map<String, PointerTarget>,
    now: Long,
    submissions: SubmittedSurfaces,
    panes: List<Pair<String, MagnifiedWindow>>,
    magnifierHands: MagnifierContacts,
    pointerControl: PointerControl,
    magnifiedTarget: (Pair<Float, Float>, Long?, String) -> PointerTarget?,
    ray: (String) -> HandRay?,
    mayMove: (String) -> Boolean,
): MouseAimResult {
    fun mouseSurface(target: PointerTarget): MouseAimSurface? {
        if (target.spaceKey == "desktop")
            return submissions.desktop(target.monitor)?.let {
                MouseAimSurface(it.pose, it.width, it.height, it.mesh)
            }
        return panes
            .firstOrNull { it.first == target.spaceKey }
            ?.second
            ?.let {
                MouseAimSurface(it.pose, it.width, it.height, it.mesh, it)
            }
    }
    fun mouseWorldContact(side: String, target: PointerTarget): FloatArray? {
        val surface = mouseSurface(target) ?: return null
        surface.window?.let { window ->
            val uv = target.paneUv ?: return null
            return magnifierCursorPoint(window, uv.first, uv.second)
        }
        val local = pointerSurfacePoint(target, surface.width, surface.height, surface.mesh)
        return transformPoint(surface.pose, local)
    }
    return aim.resolve(
        enabled,
        held,
        mode,
        heldTarget,
        hands.filterKeys(mayMove),
        now,
        ray,
        ::mouseSurface,
        ::mouseWorldContact,
        { side, target ->
            if (target?.spaceKey == "desktop") pointerControl.contactTime(side)
            else magnifierHands.contactTime(side)
        },
        magnifiedTarget,
    )
}
