package dev.floatdesk.client.input

import dev.floatdesk.client.geometry.add

/** Activation gates for independent focus, window grab, view and Hand Mouse gestures. */
internal class WorkspaceInputGate(
    private val thermalPaused: Boolean,
    private val layoutMode: Boolean,
    private val movingMagnifier: Boolean,
    private val workspacePanel: Boolean,
    private val palmPanel: Boolean,
    private val editingPalm: Boolean,
    private val paneGrabPreview: Boolean,
    private val toolbarEngaged: Boolean,
    private val toolbarHovered: Boolean,
    private val snapGridDragging: Boolean,
    private val desktopReserved: Boolean,
    private val nativeManipulation: Boolean,
    private val ambiguousHands: Boolean,
) {
    private val hardBlock =
        thermalPaused || layoutMode || movingMagnifier || workspacePanel || palmPanel || editingPalm
    val gestureBlocked = hardBlock || paneGrabPreview || toolbarEngaged || desktopReserved
    val windowGrabBlocked = gestureBlocked || ambiguousHands || nativeManipulation

    /** Whether pinches may pan and zoom. A pinch that has [engaged] ends only at a hard block. */
    fun viewBlocked(engaged: Boolean): Boolean =
        hardBlock || !engaged && (windowGrabBlocked || toolbarHovered || snapGridDragging)

    fun focusReasons(handsAvailable: Boolean, hostBusy: Boolean): String = buildList {
        if (movingMagnifier || toolbarEngaged) add("magnifier interaction")
        if (desktopReserved) add("two-hand manipulation")
        if (!handsAvailable) add("hands unavailable")
        if (workspacePanel) add("workspace panel")
        if (palmPanel || editingPalm) add("palm panel")
        if (nativeManipulation) add("native handle")
        if (hostBusy) add("host request pending")
        if (ambiguousHands) add("ambiguous hand identities")
    }
        .joinToString(",")

    fun mouseBlocked(
        engaged: Boolean,
        supportAim: Boolean,
        referenceWithoutMouseAim: Boolean,
    ): Boolean {
        val blocked =
            if (supportAim) paneGrabPreview || toolbarHovered || snapGridDragging
            else gestureBlocked
        return hardBlock || !engaged && (blocked || ambiguousHands || referenceWithoutMouseAim)
    }
}
