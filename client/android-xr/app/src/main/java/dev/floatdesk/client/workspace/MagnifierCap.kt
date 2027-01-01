// How many magnifiers a workspace may have.
package dev.floatdesk.client.workspace

/**
 * Each magnifier can show a window of its own, as a stream that the host encodes and the headset
 * decodes. Four of them, with two panels, a popup and the sharper window on the desktop, are eight
 * streams. The host allows a few more (`MAX_CONNECTIONS`), for dialogs.
 *
 * It is also the number of places that keep their surfaces, see `pane/MagnifierSlots.kt`.
 */
internal const val MaxMagnifiers = 4

/** A saved layout with more magnifiers than that is still shown completely. */
internal fun WorkspaceFile.canAddMagnifier(): Boolean = fixedMagnifiers.size < MaxMagnifiers
