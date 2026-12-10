package dev.floatdesk.client

internal suspend fun initializePaneTexture(
    curved: Boolean,
    wait: suspend (Long) -> Unit,
    tryTextureSize: () -> Boolean,
) {
    if (curved) wait(32)
    while (!tryTextureSize()) wait(32)
    // The collider and producer must wait for the final texture mutation.
    wait(32)
}
