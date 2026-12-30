package dev.floatdesk.client.surface

import android.util.Log
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpatialPointerComponent
import androidx.xr.scenecore.SpatialPointerIcon
import androidx.xr.scenecore.SurfaceEntity
import java.lang.reflect.Method

/** SceneCore 1.0 omits the surface collider switch from the public wrapper. */
internal object SurfaceInput {
    private val runtimeGetter by lazy { SurfaceEntity::class.java.getMethod("getRtEntity") }
    private val colliderMethods = mutableMapOf<Class<*>, Method>()

    /**
     * Let input pass through [surface]. Returns false if this SDK version does not allow it, and
     * then the surface must stay hidden, because it would block what is behind it.
     */
    fun disableCollider(surface: SurfaceEntity): Boolean = runCatching {
        val runtime = runtimeGetter.invoke(surface) ?: error("Surface runtime unavailable")
        val method =
            colliderMethods.getOrPut(runtime.javaClass) {
                runtime.javaClass.getMethod("setColliderEnabled", Boolean::class.javaPrimitiveType)
            }
        method.invoke(runtime, false)
        true
    }
        .getOrElse {
            Log.w("Floatdesk", "Cannot make the guide surface input-transparent", it)
            false
        }
}

/**
 * The origin and direction of the ray of an [event], in the space of the workspace [root].
 *
 * SceneCore may omit HitInfo or its position after DOWN, but every event carries the ray. An event
 * is already oriented like the root and only has the root's scale in its lengths, like its hit
 * position. Never convert it with `ActivitySpace.transformPoseTo`: that also applies the turn
 * between the two spaces, which is large when the wearer reclines, and the ray then misses.
 */
internal fun surfaceInputRay(root: Entity, event: InputEvent): Pair<FloatArray, FloatArray> {
    val scale = root.getScale(Space.ACTIVITY)
    fun lengths(v: Vector3) = floatArrayOf(v.x / scale, v.y / scale, v.z / scale)
    return lengths(event.origin) to lengths(event.direction)
}

/** Hide the system pointer on [entity] while the wearer aims by [gaze], and show it otherwise. */
internal fun updateSurfaceAimingIcon(entity: Entity?, gaze: Boolean) {
    val icon = if (gaze) SpatialPointerIcon.NONE else SpatialPointerIcon.DEFAULT
    entity?.getComponentsOfType(SpatialPointerComponent::class.java)?.forEach {
        if (it.spatialPointerIcon != icon) it.spatialPointerIcon = icon
    }
}

/** Whether the event belongs to a sequence that has already begun. */
internal fun pointerEventContinues(action: InputEvent.Action) =
    when (action) {
        InputEvent.Action.MOVE,
        InputEvent.Action.UP,
        InputEvent.Action.CANCEL -> true
        else -> false
    }

/** Log one event of a drag. [u] and [v] are the contact on the image, from 0 to 1. */
internal fun traceNativeDrag(
    surface: String,
    side: String,
    action: String,
    eventTime: String,
    hasHit: Boolean,
    hasHitPosition: Boolean,
    u: Float?,
    v: Float?,
) {
    Log.i(
        "FloatdeskDrag",
        "native surface=$surface side=$side action=$action event_time=$eventTime hit=$hasHit position=$hasHitPosition uv=$u,$v",
    )
}
