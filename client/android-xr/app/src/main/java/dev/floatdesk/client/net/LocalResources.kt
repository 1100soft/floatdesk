package dev.floatdesk.client.net

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.Locale

/**
 * Samples the app's own use of CPU, memory and GPU on a background thread.
 *
 * Cheap counters update each second; expensive PSS accounting has a separate budget. The thermal
 * status is reported each second in any case, because it can pause the video. The rest is measured
 * only while the diagnostics show it, and once a minute for the soak log. All callbacks run on the
 * sampling thread. CPU use is in percent of one core.
 */
internal class LocalResources(
    /** One of `PowerManager.THERMAL_STATUS_…`, or -1 if unknown. */
    private val thermalStatus: () -> Int = { -1 },
    /** The temperature of the [HeatSensor], or null if unknown. */
    private val celsius: () -> Float? = { null },
    private val memoryIntervalMs: Long = 5000,
    private val onThermal: (Int, Float?, Long) -> Unit = { _, _, _ -> },
    private val diagnosticsVisible: () -> Boolean = { true },
    private val onSoak: (LocalSoakSample) -> Unit = {},
    /** Receives the text for the resource display. */
    private val publish: (String) -> Unit,
) : AutoCloseable {
    /** Processor time between two calls of [percent]. */
    private class CpuMeter(private var at: Long, private var cpu: Long) {
        fun percent(now: Long, next: Long) = (next - cpu) * 100.0 / (now - at).coerceAtLeast(1)

        fun restart(now: Long, next: Long) {
            at = now
            cpu = next
        }
    }

    @Volatile private var running = true

    // Used only on the sampling thread, which starts last.
    private val memory = Debug.MemoryInfo()
    private var hasMemory = false
    private var memoryDue = 0L
    private var soakDue = 0L

    private val worker =
        Thread({ run() }, "floatdesk-resources").also {
            it.isDaemon = true
            it.start()
        }

    private fun run() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
        val startedAt = SystemClock.elapsedRealtime()
        val startedCpu = Process.getElapsedCpuTime()
        val display = CpuMeter(startedAt, startedCpu)
        val soak = CpuMeter(startedAt, startedCpu)
        while (running) {
            try {
                Thread.sleep(1000)
            } catch (_: InterruptedException) {
                break
            }
            if (!running) break
            sample(display, soak)
        }
    }

    private fun sample(display: CpuMeter, soak: CpuMeter) {
        val now = SystemClock.elapsedRealtime()
        val thermal = runCatching { thermalStatus() }.getOrDefault(-1)
        val sensor = celsius()
        onThermal(thermal, sensor, now)
        val cpu = Process.getElapsedCpuTime()
        val percent = display.percent(now, cpu)
        display.restart(now, cpu)
        val visible = diagnosticsVisible()
        val sampleSoak = now >= soakDue
        if (!visible && !sampleSoak) return
        if (now >= memoryDue) {
            hasMemory = runCatching { Debug.getMemoryInfo(memory) }.isSuccess
            memoryDue = now + memoryIntervalMs
        }
        if (sampleSoak) {
            runCatching {
                onSoak(LocalSoakSample(now, soak.percent(now, cpu), pssMiB(), thermal, sensor))
            }
                .onFailure { Log.w("Floatdesk", "Soak sample failed", it) }
            soak.restart(now, cpu)
            soakDue = now + SoakIntervalMs
        }
        if (visible) {
            val text = text(percent, thermal)
            if (running) publish(text)
        }
    }

    private fun pssMiB() = if (hasMemory) memory.totalPss / 1024.0 else null

    private fun text(cpuPercent: Double, thermal: Int): String {
        val pss =
            pssMiB()
                ?: return String.format(
                    Locale.ROOT,
                    "XR CPU(core) %.0f%% · memory unavailable · thermal %s",
                    cpuPercent,
                    thermalName(thermal),
                )
        return String.format(
            Locale.ROOT,
            "XR CPU(core) %.0f%% PSS %.0fMiB free %.0fMiB gfx %.0fMiB GPU %s · thermal %s",
            cpuPercent,
            pss,
            availableMiB() ?: 0.0,
            graphicsMiB() ?: 0.0,
            gpuPercent()?.let { String.format(Locale.ROOT, "%.0f%%", it) } ?: "n/a",
            thermalName(thermal),
        )
    }

    private fun thermalName(status: Int) =
        when (status) {
            0 -> "normal"
            1 -> "light"
            2 -> "moderate"
            3 -> "severe"
            4 -> "critical"
            5 -> "emergency"
            6 -> "shutdown"
            else -> "unavailable"
        }

    private fun graphicsMiB(): Double? = runCatching {
        memory.getMemoryStat("summary.graphics")?.toLongOrNull()?.div(1024.0)
    }
        .getOrNull()

    /** Load of the whole GPU, on headsets whose driver lets apps read it. */
    private fun gpuPercent(): Double? = runCatching {
        val (busy, total) =
            File("/sys/class/kgsl/kgsl-3d0/gpubusy").readText().trim().split(Whitespace).map {
                it.toDouble()
            }
        if (total > 0) 100 * busy / total else null
    }
        .getOrNull()

    private fun availableMiB(): Double? = runCatching {
        File("/proc/meminfo")
            .readLines()
            .firstOrNull { it.startsWith("MemAvailable:") }
            ?.substringAfter(':')
            ?.trim()
            ?.split(Whitespace)
            ?.firstOrNull()
            ?.toLongOrNull()
            ?.div(1024.0)
    }
        .getOrNull()

    override fun close() {
        running = false
        worker.interrupt()
    }

    private companion object {
        const val SoakIntervalMs = 60_000L
        val Whitespace = Regex("\\s+")
    }
}
