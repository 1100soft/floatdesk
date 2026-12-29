package dev.floatdesk.client

import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File

/** Retain low-frequency wake evidence when USB is absent and the main buffer rotates. */
internal object WakeTrace {
    private var file: File? = null

    fun install(directory: File) {
        file = File(directory, "wake-history.log")
    }

    @Synchronized
    fun record(message: String) {
        Log.i("FloatdeskWake", message)
        val target = file ?: return
        runCatching {
            if (target.length() > 64 * 1024)
                target.writeText(target.readText().takeLast(32 * 1024).substringAfter('\n'))
            target.appendText(
                "${System.currentTimeMillis()} pid=${Process.myPid()} elapsed=${SystemClock.elapsedRealtime()} $message\n"
            )
        }
    }
}
