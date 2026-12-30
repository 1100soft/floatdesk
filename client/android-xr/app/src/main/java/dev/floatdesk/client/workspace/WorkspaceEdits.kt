package dev.floatdesk.client.workspace

/**
 * This workspace with a new placement for the screen at [index]. Outside layout mode the screen
 * keeps its viewing distance, unless it was placed freely. In layout mode the first screen also
 * gets a new home. [persist] saves the result.
 */
internal fun WorkspaceFile.monitorPlaced(
    index: Int,
    placement: MonitorPlacement,
    store: WorkspaceStore,
    persist: Boolean,
): WorkspaceFile {
    val current = layouts[activeLayout] ?: return this
    if (index !in current.indices) return this
    val updated = current.toMutableList()
    updated[index] =
        if (placement.freePose || layoutModeActive) placement
        else
            store.viewerReference?.let {
                fixedDesktopDepth(placement, it, store.viewerUnitsPerMeter, sphericalWarp)
            } ?: placement
    val nextLayouts = layouts.toMutableMap()
    nextLayouts[activeLayout] = updated
    val home = if (index == 0 && layoutModeActive) updated[index].pose else desktopHome
    val next = copy(layouts = nextLayouts, desktopHome = home)
    if (persist) store.save(next)
    return next
}
