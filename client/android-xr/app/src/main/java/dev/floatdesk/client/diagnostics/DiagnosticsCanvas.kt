package dev.floatdesk.client.diagnostics

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.xr.compose.subspace.draw.scale
import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.net.DiagnosticSnapshot

/** Canvas-only diagnostics, separate from scene placement and desktop video rendering. */
internal object DiagnosticsCanvas {
    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = 60f
        }

    /** Offscreen overview used by regression checks. */
    fun draw(canvas: Canvas, snapshot: DiagnosticSnapshot, screens: FloatArray, now: Long) {
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val width = canvas.width * .40f
        val height = canvas.height * .23f
        for (i in 0..3) {
            val saved = canvas.save()
            val x = if (i % 2 == 0) 0f else canvas.width - width
            val y = if (i < 2) 0f else canvas.height - height
            canvas.clipRect(x, y, x + width, y + height)
            canvas.translate(x, y)
            canvas.scale(width / 800f, height / 400f)
            drawCluster(canvas, snapshot, screens, now, i)
            canvas.restoreToCount(saved)
        }
    }

    fun drawSurface(
        canvas: Canvas,
        snapshot: DiagnosticSnapshot,
        screens: FloatArray,
        now: Long,
        layout: HudSurfaceLayout,
    ) {
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        for ((index, r) in layout.regions.withIndex()) {
            val left = r.left * canvas.width
            val top = r.top * canvas.height
            val width = (r.right - r.left) * canvas.width
            val height = (r.bottom - r.top) * canvas.height
            val saved = canvas.save()
            canvas.clipRect(left, top, left + width, top + height)
            canvas.translate(left, top)
            canvas.scale(width / 800f, height / 400f)
            drawCluster(canvas, snapshot, screens, now, index)
            canvas.restoreToCount(saved)
        }
    }

    fun qualityText(snapshot: DiagnosticSnapshot): String {
        return snapshot.sampling.replace(" · ", "\n").ifEmpty { "Waiting for video" }
    }

    fun drawCluster(
        canvas: Canvas,
        snapshot: DiagnosticSnapshot,
        screens: FloatArray,
        now: Long,
        index: Int,
    ) {
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val state = snapshot.state
        if (index < 2 && !state.showResources || index >= 2 && !state.showOverlay) return
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(165, 12, 20, 30)
        canvas.drawRect(0f, 0f, 800f, 400f, paint)
        val title = listOf("HOST", "HEADSET", "STREAM", "QUALITY")[index]
        fun metric(text: String, label: String) =
            Regex(Regex.escape(label) + "\\s+([^\\s]+)").find(text)?.groupValues?.get(1) ?: "—"
        fun value(text: String, suffix: String) = Regex("[0-9.]+" + suffix).find(text)?.value ?: "—"
        val host = state.hostResources
        val local = state.localResources
        val text =
            when (index) {
                0 ->
                    "CPU ${metric(host,"CPU(core)")} GPU ${metric(host,"GPU(proc)")}\n" +
                        "RAM ${metric(host,"RSS").replace("MiB","M")} free ${metric(host,"free").replace("MiB","M")}\n" +
                        "${value(host,"fps")} ${value(host,"Mbps")}\nCap ${metric(host,"cap")} Enc ${metric(host,"enc")}"
                1 ->
                    "CPU ${metric(local,"CPU(core)")} GPU ${metric(local,"GPU")}\n" +
                        "RAM ${metric(local,"PSS").replace("MiB","M")} Gfx ${metric(local,"gfx").replace("MiB","M")}\n" +
                        "Free ${metric(local,"free").replace("MiB","M")} T:${metric(local,"thermal").replace("unavailable","n/a")}\nImage ${metric(snapshot.presentation,"Image")}\n" +
                        "Draw ${metric(snapshot.presentation,"redraw").replace(".0fps","fps")} GL${metric(snapshot.presentation,"submit")}"
                2 -> snapshot.presentation.replace(" · ", "\n")
                else -> qualityText(snapshot)
            }
        paint.style = Paint.Style.FILL
        paint.color =
            when (index) {
                0 -> Color.CYAN
                1 -> Color.rgb(210, 170, 255)
                2 -> Color.rgb(150, 255, 190)
                else -> Color.rgb(255, 210, 100)
            }
        paint.textSize = 64f
        paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        val titleInk = android.graphics.Rect()
        paint.getTextBounds(title, 0, title.length, titleInk)
        val titleBaseline = 12f - titleInk.top
        canvas.drawText(title, 18f, titleBaseline, paint)
        paint.typeface = Typeface.MONOSPACE
        paint.textSize = 60f
        val bodyInk = android.graphics.Rect()
        val sample = "Agjp0123456789"
        paint.getTextBounds(sample, 0, sample.length, bodyInk)
        val headerBottom = maxOf(titleBaseline + titleInk.bottom, if (index == 3) 78f else 0f)
        val bodyBaseline = headerBottom + 16f - bodyInk.top
        val lineStep = bodyInk.height() + 6f
        val left = 18f
        val maxWidth = 780f - left
        var row = 0
        for (paragraph in text.lines()) {
            var remaining = paragraph
            while (
                remaining.isNotEmpty() &&
                    row < 5 &&
                    bodyBaseline + row * lineStep + bodyInk.bottom <= 396f
            ) {
                val fit = paint.breakText(remaining, true, maxWidth, null).coerceAtLeast(1)
                val end =
                    if (fit < remaining.length)
                        remaining.lastIndexOf(' ', fit).takeIf { it > 0 } ?: fit
                    else fit
                canvas.drawText(
                    remaining.substring(0, end),
                    left,
                    bodyBaseline + row * lineStep,
                    paint,
                )
                remaining = remaining.substring(end).trimStart()
                row++
            }
        }
        if (index == 3) {
            val map = RectF(610f, 12f, 780f, 78f)
            fun rect(r: FocusRect) =
                RectF(
                    map.left + r.left * map.width(),
                    map.top + r.top * map.height(),
                    map.left + r.right * map.width(),
                    map.top + r.bottom * map.height(),
                )
            paint.strokeWidth = 3f
            for (i in 0 until screens.size / 4) {
                val n = i * 4
                val r = rect(FocusRect(screens[n], screens[n + 1], screens[n + 2], screens[n + 3]))
                paint.style = Paint.Style.STROKE
                paint.color = Color.LTGRAY
                canvas.drawRect(r, paint)
                paint.style = Paint.Style.FILL
                paint.textSize = 24f
                canvas.drawText("${i+1}", r.centerX() - 8f, r.centerY() + 10f, paint)
            }
            paint.style = Paint.Style.STROKE
        }
    }
}
