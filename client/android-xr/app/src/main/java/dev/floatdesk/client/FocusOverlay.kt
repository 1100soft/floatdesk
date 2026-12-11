package dev.floatdesk.client

import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.media.VideoAim

internal fun focusOutlines(targets:List<FocusTarget>, mapping:ScreenPresentation):VideoAim {
    val segments=ArrayList<Float>()
    val colors=ArrayList<Float>()
    for(target in targets)for(rect in mapping.displayPieces(target.rect)){
        val rgb=if(target.windowId==null)listOf(.4236f,.9777f,1f) else listOf(.757f,.502f,1f)
        segments.addAll(listOf(rect.left,rect.top,rect.right,rect.top,rect.right,rect.top,rect.right,rect.bottom,
            rect.right,rect.bottom,rect.left,rect.bottom,rect.left,rect.bottom,rect.left,rect.top))
        repeat(4){colors.addAll(rgb)}
    }
    return VideoAim(segments.toFloatArray(),colors=colors.toFloatArray())
}
