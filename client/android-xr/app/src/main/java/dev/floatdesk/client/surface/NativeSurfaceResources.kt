package dev.floatdesk.client.surface

import androidx.xr.scenecore.SurfaceEntity
import dev.floatdesk.client.geometry.BoundedHistory
import dev.floatdesk.client.geometry.VideoGeometry

/** Native upload storage is shared by desktop and magnifier paths, validated before JNI. */
@android.annotation.SuppressLint("RestrictedApi")
internal fun nativeVideoMesh(geometry: VideoGeometry): SurfaceEntity.Shape {
    val vertices = geometry.positions.size / 3
    require(
        vertices >= 3 && geometry.positions.size % 3 == 0 && geometry.texCoords.size == vertices * 2
    )
    require(
        geometry.indices.size >= 3 &&
            geometry.indices.size % 3 == 0 &&
            geometry.indices.all { it in 0 until vertices }
    )
    require(geometry.positions.all { it.isFinite() } && geometry.texCoords.all { it.isFinite() })
    fun floats(values: FloatArray) =
        java.nio.ByteBuffer.allocateDirect(values.size * 4)
            .order(java.nio.ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(values)
                rewind()
            }
    // Submit independent triangles. Avoid the SDK's indexed native upload/lifetime
    // path as a mitigation for the observed native mesh-upload faults.
    val positions =
        FloatArray(geometry.indices.size * 3) { i ->
            geometry.positions[geometry.indices[i / 3] * 3 + i % 3]
        }
    val texCoords =
        FloatArray(geometry.indices.size * 2) { i ->
            geometry.texCoords[geometry.indices[i / 2] * 2 + i % 2]
        }
    return SurfaceEntity.Shape.CustomMesh(
        SurfaceEntity.Shape.TriangleMesh(floats(positions), floats(texCoords), null)
    )
}

/** Record a new [shape] of a surface. Call it right before the shape is set. */
@android.annotation.SuppressLint("RestrictedApi")
internal fun journalShape(
    tag: NativeTag,
    shape: SurfaceEntity.Shape,
    detail: () -> String = { "" },
) =
    if (shape is SurfaceEntity.Shape.CustomMesh)
        NativeJournal.shape(tag, "mesh", shape.leftEye.positions.capacity() / 3, detail)
    else NativeJournal.shape(tag, "quad", 4, detail)

/** Bytes the native side has to copy for [shape]. A quad needs none. */
@android.annotation.SuppressLint("RestrictedApi")
internal fun nativeShapeUploadBytes(shape: SurfaceEntity.Shape): Long {
    fun bytes(mesh: SurfaceEntity.Shape.TriangleMesh) =
        4L *
            (mesh.positions.capacity().toLong() +
                mesh.texCoords.capacity() +
                (mesh.indices?.capacity() ?: 0))
    if (shape !is SurfaceEntity.Shape.CustomMesh) return 0L
    return bytes(shape.leftEye) +
        (shape.rightEye?.takeUnless { it === shape.leftEye }?.let { bytes(it) } ?: 0)
}

/**
 * Keeps the buffers of recent meshes alive. Native code may still read them after the surface has
 * been given another shape.
 */
@android.annotation.SuppressLint("RestrictedApi")
internal class RetainedSurfaceShapes(maxEntries: Int = 512, maxBytes: Long = 64L * 1024 * 1024) {
    private val history = BoundedHistory(maxEntries, maxBytes, ::nativeShapeUploadBytes)

    fun retain(shape: SurfaceEntity.Shape) = history.retain(shape)
}

/**
 * New shared memory of [bytes] bytes as a plain descriptor. The platform hands it out only through
 * a parcel.
 */
internal fun sharedMemoryDescriptor(bytes: Int): android.os.ParcelFileDescriptor {
    val parcel = android.os.Parcel.obtain()
    try {
        android.os.SharedMemory.create("floatdesk-renderer-check", bytes).use { memory ->
            memory.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            return parcel.readFileDescriptor()
        }
    } finally {
        parcel.recycle()
    }
}
