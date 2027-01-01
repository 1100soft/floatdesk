// Reading the temperature that Android's thermal level is made from.
package dev.floatdesk.client.net

import java.io.File

/**
 * The temperature sensor next to the headset's processor.
 *
 * Android has an interface for the distance to the next thermal level (`getThermalHeadroom`), but
 * on the Galaxy XR it has no value. The kernel's sensor files are readable for apps there. On a
 * device without this sensor [celsius] is always null. Used on one thread.
 */
internal class HeatSensor(private val zones: File = File("/sys/class/thermal")) {
    private val file: File? by lazy {
        runCatching {
            zones.listFiles().orEmpty().firstOrNull {
                it.name.startsWith("thermal_zone") &&
                    runCatching { File(it, "type").readText().trim() }.getOrNull() == SensorType
            }
        }
            .getOrNull()
            ?.let { File(it, "temp") }
    }

    /** The temperature now, or null if it cannot be read or is no plausible value. */
    fun celsius(): Float? = runCatching {
        file?.readText()?.trim()?.toInt()?.div(1000f)
    }
        .getOrNull()
        ?.takeIf { it in 1f..150f }

    private companion object {
        const val SensorType = "sys-therm-0"
    }
}
