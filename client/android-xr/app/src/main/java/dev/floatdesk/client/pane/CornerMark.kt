package dev.floatdesk.client.pane

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.atan2

/**
 * Draw the resize mark of the corner at [sx], [sy], each -1 or 1 with y pointing up. [thick] is for
 * an aimed handle, and [glow] adds the halo of a held one.
 */
internal fun drawRoundedCorner(
    canvas: Canvas,
    sx: Int,
    sy: Int,
    thick: Boolean,
    glow: Boolean,
) {
    val n = canvas.width.toFloat()
    val stroke = n * .05f
    // The bitmap centre is the object corner. The mark occupies the outer quadrant only,
    // out to its midpoint, so four marks on a point form a rounded square of side n/2.
    val reach = n * .25f - stroke * .5f
    val radius = reach * .5f
    val ou = sx.toFloat()
    val ov = -sy.toFloat()
    val cx = n * .5f
    val cy = n * .5f
    fun at(pu: Float, pv: Float) = floatArrayOf(cx + ou * pu, cy + ov * pv)
    val start = at(0f, reach)
    val arcStart = at(reach - radius, reach)
    val end = at(reach, 0f)
    val centre = at(reach - radius, reach - radius)
    val path = Path()
    path.moveTo(start[0], start[1])
    path.lineTo(arcStart[0], arcStart[1])
    val startAngle = Math.toDegrees(atan2(ov.toDouble(), 0.0)).toFloat()
    val endAngle = Math.toDegrees(atan2(0.0, ou.toDouble())).toFloat()
    var sweep = endAngle - startAngle
    if (sweep > 180f) sweep -= 360f
    if (sweep <= -180f) sweep += 360f
    path.arcTo(
        RectF(
            centre[0] - radius,
            centre[1] - radius,
            centre[0] + radius,
            centre[1] + radius,
        ),
        startAngle,
        sweep,
        false,
    )
    path.lineTo(end[0], end[1])
    fun ink(color: Int, width: Float) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = width
            strokeCap = Paint.Cap.BUTT
            strokeJoin = Paint.Join.ROUND
        }
    val weight = if (thick || glow) stroke * 1.85f else stroke
    if (glow) {
        // Wide faint rings. They stack to a soft white cloud beside the stroke, then the
        // cyan covers the mark.
        val steps = 18
        val spread = n * .42f
        for (i in steps downTo 1) {
            val halo = ink(Color.argb(22, 255, 255, 255), weight + spread * (i / steps.toFloat()))
            halo.strokeCap = Paint.Cap.ROUND
            halo.strokeJoin = Paint.Join.ROUND
            canvas.drawPath(path, halo)
        }
    }
    canvas.drawPath(path, ink(Color.CYAN, weight))
}
