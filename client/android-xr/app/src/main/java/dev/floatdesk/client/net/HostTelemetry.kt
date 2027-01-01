package dev.floatdesk.client.net

import dev.floatdesk.client.surface.NativeVideoCounts
import java.util.Locale
import org.json.JSONObject

/** The host's `resourceStats` reply. A value the host could not measure is null. */
internal class HostResourceStats(private val stats: JSONObject) {
    private fun number(key: String) = stats.optDouble(key, Double.NaN).takeIf { it.isFinite() }

    /** [at] is the time of arrival in elapsed milliseconds. */
    fun soakSample(at: Long) = HostSoakSample(at, number("cpuPct"), number("rssMiB"), number("fps"))

    /** Two lines for the resource display. */
    fun text(): String {
        val gpu = number("gpuPct")?.let { String.format(Locale.ROOT, "%.0f%%", it) } ?: "n/a"
        val stages =
            if (number("captureMs") != null && number("encodeMs") != null)
                String.format(
                    Locale.ROOT,
                    "cap %.1fms enc %.1fms",
                    number("captureMs"),
                    number("encodeMs"),
                )
            else "view timing n/a"
        return String.format(
            Locale.ROOT,
            "Host CPU(core) %.0f%% RSS %.0fMiB free %.0fMiB GPU(proc) %s\nHost video %.1ffps %.1fMbps · %s",
            number("cpuPct") ?: 0.0,
            number("rssMiB") ?: 0.0,
            number("availableMiB") ?: 0.0,
            gpu,
            number("fps") ?: 0.0,
            number("mbps") ?: 0.0,
            stages,
        )
    }
}

/**
 * The minute sample that `scripts/headset-matrix.py` reads from the log. Unknown values are null.
 */
internal fun soakSampleJson(
    processId: Int,
    local: LocalSoakSample,
    surfaces: NativeVideoCounts,
    rendering: Boolean,
    heat: HeatStep,
    frames: FrameRates?,
    host: HostSoakSample?,
): JSONObject {
    val missing = JSONObject.NULL
    return JSONObject()
        .put("pid", processId)
        .put("elapsedMs", local.at)
        .put("live", surfaces.live)
        .put("retired", surfaces.retired)
        .put("released", surfaces.released)
        .put("xrCpuPct", local.cpuPct)
        .put("xrPssMiB", local.pssMiB ?: missing)
        .put("thermal", local.thermal)
        .put("rendering", rendering)
        .put("thermalPaused", heat == HeatStep.Paused)
        .put("sensorC", local.celsius ?: missing)
        .put("heat", heat.name)
        .put("imageFps", frames?.imageFps ?: missing)
        .put("redrawFps", frames?.redrawFps ?: missing)
        .put("hostCpuPct", host?.cpuPct ?: missing)
        .put("hostRssMiB", host?.rssMiB ?: missing)
        .put("hostFps", host?.fps ?: missing)
}
