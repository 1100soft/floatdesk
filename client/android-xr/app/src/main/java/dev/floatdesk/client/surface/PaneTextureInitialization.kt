package dev.floatdesk.client.surface

/**
 * Give a new pane canvas its texture size before anything uses it.
 *
 * [tryTextureSize] asks the gate and returns false until it is the turn of this surface. The
 * pauses, in milliseconds, put each native change into a frame of its own. A [curved] canvas needs
 * one more after its creation.
 */
internal suspend fun initializePaneTexture(
    curved: Boolean,
    lifecycle: NativeSurfaceLifecycle,
    wait: suspend (Long) -> Unit,
    tryTextureSize: () -> Boolean,
) {
    if (curved) wait(32)
    while (!tryTextureSize()) wait(32)
    // The collider and producer must wait for the final texture mutation.
    wait(32)
    check(lifecycle.textureSettled()) { "Native surface left texture initialization out of order" }
}
