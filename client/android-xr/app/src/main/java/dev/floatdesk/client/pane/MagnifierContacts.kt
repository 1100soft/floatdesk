package dev.floatdesk.client.pane

import dev.floatdesk.client.workspace.WorkspaceFile

/** One owner per pointer. Disposing an old pane must not clear a newer pane's hover. */
internal class MagnifierContacts(
    private val points: MutableMap<String, Pair<Float, Float>> = linkedMapOf()
) : Map<String, Pair<Float, Float>> by points {
    private val owners = mutableMapOf<String, String>()
    private val windows = mutableMapOf<String, Long>()
    private val beamContacts = mutableMapOf<String, FloatArray>()

    fun beamContact(side: String) = beamContacts[side]

    private val contactTimes = mutableMapOf<String, Long>()

    fun contactTime(side: String?) = contactTimes[side]

    fun update(
        owner: String,
        side: String,
        point: Pair<Float, Float>?,
        window: Long?,
        now: Long = 0L,
        beamContact: FloatArray? = null,
    ) {
        if (point == null) {
            if (owners[side] == owner) {
                points.remove(side)
                beamContacts.remove(side)
                contactTimes.remove(side)
                owners.remove(side)
                windows.remove(side)
            }
        } else {
            points[side] = point
            if (beamContact == null) beamContacts.remove(side) else beamContacts[side] = beamContact
            contactTimes[side] = now
            owners[side] = owner
            if (window != null) windows[side] = window else windows.remove(side)
        }
    }

    /** Drop every contact that [owner] still holds. Contacts of other panes stay. */
    fun release(owner: String) =
        owners.filterValues { it == owner }.keys.forEach { update(owner, it, null, null) }

    fun owner(side: String) = owners[side]

    fun window(side: String) = windows[side]

    fun paneKey(side: String): String? =
        owner(side)?.let { owner ->
            PaneKeys.presented(owner, window(side))
        }

    fun clear() {
        points.clear()
        beamContacts.clear()
        contactTimes.clear()
        owners.clear()
        windows.clear()
    }
}

/** Presentation and hit routing share this policy, including pinned panes. */
internal fun magnifierSurfacesAllowed(
    enabled: Boolean,
    sceneActive: Boolean,
    workspaceOpen: Boolean,
) = enabled && sceneActive && !workspaceOpen

/** Whether the current settings show the pane [key], for the cursor map and for pointer hits. */
internal fun workspacePaneIncluded(
    key: String,
    workspace: WorkspaceFile,
    sceneActive: Boolean,
    displaysOpen: Boolean,
): Boolean =
    when {
        key == PaneKeys.Reference -> workspace.desktopReference
        PaneKeys.isMenu(key) -> sceneActive && !displaysOpen
        PaneKeys.isShell(key) ->
            magnifierSurfacesAllowed(workspace.magnifySystemPanels, sceneActive, displaysOpen)
        else -> workspace.magnifyWindow && workspace.fixedMagnifiers.any { it.id == key }
    }

/** Resolve the nearest visible support pane, retaining the first valid eye contact per pane. */
internal fun foregroundPaneGaze(
    panes: List<Pair<String, MagnifiedWindow>>,
    eyeRays: List<Pair<FloatArray, FloatArray>>,
    units: Float,
    desktopDepth: (Int) -> Float?,
): Triple<MagnifiedWindow, Pair<Float, Float>, String>? =
    panes
        .mapNotNull { (key, window) ->
            eyeRays.indices.firstNotNullOfOrNull { i ->
                val (origin, direction) = eyeRays[i]
                val depth =
                    surfaceRayDistance(
                        window.pose,
                        window.width,
                        window.height,
                        window.mesh,
                        origin,
                        direction,
                    ) ?: return@firstNotNullOfOrNull null
                val behindDesktop =
                    !PaneKeys.isMenu(key) &&
                        desktopDepth(i)?.let { it + .002f * units < depth } == true
                if (behindDesktop) null
                else
                    magnifierPoint(window, origin, direction)?.let { uv ->
                        depth to Triple(window, uv, key)
                    }
            }
        }
        .minByOrNull { it.first }
        ?.second
