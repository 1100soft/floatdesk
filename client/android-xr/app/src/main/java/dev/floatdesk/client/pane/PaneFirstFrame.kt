package dev.floatdesk.client.pane

/** Give a companion's first opaque frame time to settle before the desktop mesh cuts around it. */
internal inline fun revealPaneFirstFrame(
    regionId: Long?,
    detachedCompanion: Boolean = false,
    acceptPresentation: () -> Boolean,
    deferDesktopMesh: () -> Unit,
    reveal: () -> Unit,
) {
    if (!acceptPresentation()) return
    if (regionId != null || detachedCompanion) deferDesktopMesh()
    reveal()
}
