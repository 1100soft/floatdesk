package dev.floatdesk.client.surface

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
