package dev.floatdesk.client

import dev.floatdesk.client.workspace.Pose

/** Use canvas-local extents for both the pane's collider and the video aperture. */
internal fun retainedPaneAperture(
    requested:MagnifiedWindow,
    canvas:MagnifiedWindow,
    viewer:Pose,
    child:Boolean,
    presentationScale:Float,
    resizable:Boolean=false,
):MagnifiedWindow {
    val extent=canvas.width-.01f*canvas.units
    val aspect=requested.sourceWidth.toFloat()/requested.sourceHeight.coerceAtLeast(1)
    val (width,height)=if(child || resizable)companionApertureSize(requested.width,requested.height,presentationScale)
        else (extent*minOf(1f,aspect)) to (extent*minOf(1f,1f/aspect))
    val sphere=requireNotNull(canvas.mesh)
    val pose=if(requested.anchoredPlacement)aimRetainedPaneSphere(requested.pose,sphere,viewer)
        else centerPaneSphere(requested.pose,sphere,viewer)
    return requested.copy(pose=pose,width=width,height=height,mesh=sphere.forSphericalAperture(width,height))
}

/** Convert one submitted pane frame into the retained canvas frame used by both video and input. */
internal fun retainedPaneCanvasFrame(pane:MagnifiedWindow,presentationScale:Float):MagnifiedWindow {
    val scale=presentationScale.takeIf{it.isFinite() && it>0f} ?: 1f
    return pane.copy(width=pane.width/scale,height=pane.height/scale,
        mesh=pane.mesh?.uniformlyScaled(1f/scale))
}
