package dev.floatdesk.client

internal data class WorkspaceGazeFrame(
    val desktopTarget: PointerTarget?,
    val paneGaze: Triple<MagnifiedWindow, Pair<Float, Float>, String>?,
    val rawTarget: PointerTarget?,
    val pointerTarget: PointerTarget?,
    val toolbarGaze: Boolean,
    val desktopHitCount: Int,
)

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
            ?.takeUnless { it.third == "reference" }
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

/** Resolve Hand Mouse against submitted geometry, keeping the held contact's source identity. */
internal fun resolveWorkspaceMouseAim(
    aim: HandMouseAim,
    enabled: Boolean,
    held: Boolean,
    mode: PointerMode,
    heldTarget: PointerTarget?,
    hands: Map<String, PointerTarget>,
    now: Long,
    units: Float,
    eye: FloatArray?,
    submissions: SubmittedSurfaces,
    panes: List<Pair<String, MagnifiedWindow>>,
    magnifierHands: MagnifierContacts,
    pointerControl: PointerControl,
    magnifiedTarget: (Pair<Float, Float>, Long?, String) -> PointerTarget?,
    wristInDesk: (String?) -> FloatArray?,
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
        hands,
        now,
        units,
        eye,
        wristInDesk,
        ::mouseSurface,
        ::mouseWorldContact,
        { side, target ->
            if (target?.spaceKey == "desktop") pointerControl.contactTime(side)
            else magnifierHands.contactTime(side)
        },
        magnifiedTarget,
    )
}
