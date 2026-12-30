package dev.floatdesk.client.net

import android.os.SystemClock
import android.util.Log
import dev.floatdesk.client.cursor.CursorTopology
import dev.floatdesk.client.cursor.coarsened
import dev.floatdesk.client.cursor.debugSegments
import dev.floatdesk.client.cursor.wires
import dev.floatdesk.client.media.ScreenPresentation
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Sends the cursor map to the host, which moves the real cursor along it. A map is sent when it
 * changes, when the host may have lost it (a new [epoch]) and otherwise every [RepeatMs], because
 * UDP may drop one. Runs on main.
 */
internal class CursorMapPublisher(
    /** Changes when everything the host knew about this client is void. */
    private val epoch: AtomicInteger,
    private val send: (ByteArray) -> Unit,
    /** Left, top, width and height of the host's desktop in pixels. */
    private val desktopBounds: () -> IntArray?,
    private val presentation: () -> ScreenPresentation,
    /** What the log line says about the state of rendering. */
    private val renderState: () -> String,
    /** Called when a map without patches is published: no pane owns the cursor then. */
    private val emptied: () -> Unit,
) {
    /** Outlines of the published patches for the diagnostics overlay. */
    @Volatile
    var debugSegments = floatArrayOf()
        private set

    /**
     * Connections between patches by the key of the patch behind: pairs of points in that pane's
     * own normalized coordinates, four floats per line.
     */
    @Volatile
    var wires = emptyMap<String, FloatArray>()
        private set

    private val sequence = AtomicLong()
    private var last: CursorTopology? = null
    private var lastJson = ""
    private var lastSummary = ""
    private var sentAt = 0L
    private var sentEpoch = -1

    fun publish(map: CursorTopology) {
        val now = SystemClock.uptimeMillis()
        if (last == map) {
            if (sentEpoch != epoch.get() || now - sentAt >= RepeatMs) {
                sentEpoch = epoch.get()
                sentAt = now
                send(lastJson)
            }
            return
        }
        var actual = map
        var json = actual.toCursorMapJson()
        var coarsened = false
        while (json.toByteArray(Charsets.UTF_8).size > MaxJsonBytes) {
            val next = actual.coarsened()
            actual = if (next.patches.size < actual.patches.size) next else CursorTopology()
            coarsened = true
            json = actual.toCursorMapJson()
        }
        logChange(actual, coarsened)
        if (actual.patches.isEmpty()) emptied()
        debugSegments = actual.debugSegments()
        wires = paneWires(actual)
        last = map
        lastJson = json
        sentAt = now
        sentEpoch = epoch.get()
        send(json)
    }

    private fun logChange(map: CursorTopology, coarsened: Boolean) {
        val summary =
            map.patches.joinToString(";") { patch ->
                "${patch.key}:${if(patch.front)1 else 0}:${patch.source.left.toInt()},${patch.source.top.toInt()},${patch.source.right.toInt()},${patch.source.bottom.toInt()}"
            } + "|scale=${map.scale.first},${map.scale.second}|coarsened=$coarsened"
        if (summary == lastSummary) return
        Log.i(
            "FloatdeskCursor",
            "map topology epoch=${epoch.get()} ${renderState()} patches=${map.patches.size} rows=$summary",
        )
        lastSummary = summary
    }

    private fun paneWires(map: CursorTopology): Map<String, FloatArray> {
        val bounds = desktopBounds()
        return map.wires()
            .groupBy { it.back }
            .mapValues { (key, rows) ->
                val pieces = map.patches.filter { it.key == key }
                val l = pieces.minOf { it.source.left }
                val r = pieces.maxOf { it.source.right }
                val t = pieces.minOf { it.source.top }
                val b = pieces.maxOf { it.source.bottom }
                fun point(p: Pair<Float, Float>): Pair<Float, Float> {
                    if (key == "desktop" && bounds != null)
                        return presentation()
                            .extendedDisplayPoint(
                                (p.first - bounds[0]) / bounds[2],
                                (p.second - bounds[1]) / bounds[3],
                            ) ?: (0f to 0f)
                    return (p.first - l) / (r - l) to (p.second - t) / (b - t)
                }
                rows
                    .flatMap {
                        val a = point(it.a)
                        val b = point(it.b)
                        listOf(a.first, a.second, b.first, b.second)
                    }
                    .toFloatArray()
            }
    }

    private fun send(json: String) =
        send(
            Protocol.workspace(
                org.json.JSONObject(json).put("sequence", sequence.incrementAndGet()).toString()
            )
        )

    private companion object {
        const val RepeatMs = 400L
        /** Leaves room for the packet header and the sequence within one UDP datagram. */
        const val MaxJsonBytes = 60000
    }
}
