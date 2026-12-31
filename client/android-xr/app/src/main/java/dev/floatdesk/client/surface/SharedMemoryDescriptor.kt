// The memory that RendererCheck offers to the renderer.
package dev.floatdesk.client.surface

import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.SharedMemory

/**
 * New shared memory of [bytes] bytes as a plain descriptor. The platform hands it out only through
 * a parcel.
 */
internal fun sharedMemoryDescriptor(bytes: Int): ParcelFileDescriptor {
    val parcel = Parcel.obtain()
    try {
        SharedMemory.create("floatdesk-renderer-check", bytes).use { memory ->
            memory.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            return parcel.readFileDescriptor()
        }
    } finally {
        parcel.recycle()
    }
}
