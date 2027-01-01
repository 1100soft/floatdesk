// Releasing a glTF model that was loaded for one use, such as the still image of a grab.
package dev.floatdesk.client.surface

import android.annotation.SuppressLint
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.GltfModel

/**
 * Destroy [entity], the only instance of [model], and some time later the model with its materials.
 *
 * The renderer gets the two on different ways. If the materials went at once, a change that is
 * still under way could refer to them, which aborts the process. [retire] runs each step as a
 * surface transaction of its own, in order, and lets the first settle before the second.
 */
@SuppressLint("RestrictedApi")
internal fun retireOwnedGltf(
    model: GltfModel,
    entity: Entity?,
    tag: NativeTag,
    retire: (NativeTag, () -> Unit) -> Unit,
) {
    // The end of the session disposes the instance itself, and then owns the model too.
    var owned = true
    if (entity != null)
        retire(tag) {
            if (entity.isDisposed) owned = false
            else NativeJournal.native(tag, "dispose", "target=gltf-entity") { entity.dispose() }
        }
    retire(tag) { if (owned) NativeJournal.native(tag, "gltf-release") { model.close() } }
}
