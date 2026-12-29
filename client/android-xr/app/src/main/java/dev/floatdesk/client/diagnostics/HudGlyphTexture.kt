package dev.floatdesk.client.diagnostics

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.xr.compose.subspace.draw.scale
import dev.floatdesk.client.net.DiagnosticSnapshot

/** Owns one reusable 800 × 400 glyph bitmap for a diagnostics patch on the UI draw path. */
internal class HudGlyphTexture : AutoCloseable {
    val bitmap =
        android.graphics.Bitmap.createBitmap(800, 400, android.graphics.Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var stamp = Long.MIN_VALUE
    private var state: DiagnosticSnapshot? = null
    var topology = floatArrayOf()
    private var mapOnly = false
    private var closed = false

    private fun update(
        value: DiagnosticSnapshot,
        screens: FloatArray,
        now: Long,
        index: Int,
        mapOnly: Boolean,
    ) {
        if (stamp == now && state === value && this.mapOnly == mapOnly) return
        this.mapOnly = mapOnly
        if (mapOnly) bitmap.eraseColor(Color.TRANSPARENT)
        else DiagnosticsCanvas.drawCluster(Canvas(bitmap), value, screens, now, index)
        if (index == 3 && topology.isNotEmpty()) drawTopology(Canvas(bitmap), topology)
        stamp = now
        state = value
    }

    @JvmOverloads
    fun draw(
        canvas: Canvas,
        value: DiagnosticSnapshot,
        screens: FloatArray,
        now: Long,
        index: Int,
        columns: Int,
        rows: Int,
        vertices: FloatArray,
        mapOnly: Boolean = false,
    ) {
        if (closed) return
        update(value, screens, now, index, mapOnly)
        canvas.drawBitmapMesh(bitmap, columns, rows, vertices, 0, null, 0, paint)
    }

    private fun drawTopology(canvas: Canvas, lines: FloatArray) {
        val xs = lines.indices.filter { it % 5 == 0 || it % 5 == 2 }.map { lines[it] }
        val ys = lines.indices.filter { it % 5 == 1 || it % 5 == 3 }.map { lines[it] }
        val l = xs.minOrNull() ?: return
        val r = xs.maxOrNull() ?: return
        val t = ys.minOrNull() ?: return
        val b = ys.maxOrNull() ?: return
        val scale = minOf(740f / (r - l).coerceAtLeast(.001f), 195f / (b - t).coerceAtLeast(.001f))
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(230, 12, 20, 30)
        canvas.drawRect(0f, 184f, 800f, 400f, paint)
        paint.strokeWidth = 2f
        for (i in lines.indices step 5) {
            paint.color =
                when {
                    lines[i + 4] > 1f -> Color.rgb(255, 190, 70)
                    lines[i + 4] > 0f -> Color.rgb(190, 135, 255)
                    else -> Color.rgb(100, 220, 240)
                }
            fun x(v: Float) = 400f + (v - (l + r) * .5f) * scale
            fun y(v: Float) = 290f + (v - (t + b) * .5f) * scale
            canvas.drawLine(x(lines[i]), y(lines[i + 1]), x(lines[i + 2]), y(lines[i + 3]), paint)
        }
    }

    // Compose/RenderThread can retain recorded draws after disposal. Let the bitmap be
    // collected with those references instead of recycling storage they may still use.
    override fun close() {
        closed = true
    }
}
