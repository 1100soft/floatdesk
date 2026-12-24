package dev.floatdesk.client.input

/** Keep the last rendered contact through the frame that releases a drag. */
internal class MouseDragBeam {
    private var dragging = false
    private var contact: FloatArray? = null
    var releasedThisFrame = false
        private set

    fun beginFrame() {
        releasedThisFrame = false
    }

    fun sample(mouse: MouseGestureOutput, aim: PointerTarget?, aimContact: FloatArray?): Boolean {
        val usesAim = mouse.target === aim
        if (mouse.dragging && mouse.target != null && usesAim) contact = aimContact
        if (mouse.dragging == dragging) return false
        dragging = mouse.dragging
        if (!dragging) releasedThisFrame = true else if (!usesAim) contact = null
        return true
    }

    fun endpoint(idleContact: FloatArray?): FloatArray? =
        if (releasedThisFrame || dragging) contact else idleContact
}
