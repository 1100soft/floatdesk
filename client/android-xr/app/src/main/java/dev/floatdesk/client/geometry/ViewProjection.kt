package dev.floatdesk.client.geometry

/**
 * A shift of the picture inside an unchanged surface: for every place on the physical surface, the
 * place in the source picture to show there. Both are image coordinates from 0 to 1, from the left
 * and the top edge. Sphere vertices, native colliders and output boundaries never change with it.
 *
 * The video compositor applies it on the GPU from [encodedRgba]. It is an immutable grid of
 * [columns] by [rows] cells whose corners hold the source coordinates in [sourceUV], u and v in
 * turn. [bounds] lists the separate screens as left, top, right and bottom. The shift fades to zero
 * at their edges, so no screen's picture leaks into another.
 */
internal class ViewProjection(
    val columns: Int,
    val rows: Int,
    val sourceUV: FloatArray,
    val bounds: FloatArray,
) {
    init {
        require(
            columns > 0 &&
                rows > 0 &&
                sourceUV.size == (columns + 1) * (rows + 1) * 2 &&
                sourceUV.all { it.isFinite() && it in 0f..1f }
        )
    }

    /** [sourceUV] as a texture: u in red and green, v in blue and alpha, high byte first. */
    val encodedRgba =
        ByteArray((columns + 1) * (rows + 1) * 4).also { out ->
            for (i in 0 until sourceUV.size / 2) for (axis in 0..1) {
                val value = (sourceUV[i * 2 + axis] * 65535f + .5f).toInt().coerceIn(0, 65535)
                out[i * 4 + axis * 2] = (value ushr 8).toByte()
                out[i * 4 + axis * 2 + 1] = value.toByte()
            }
        }

    /** The place in the source picture shown at ([u], [v]) on the surface. */
    fun source(u: Float, v: Float): FloatArray {
        var rect = -1
        for (i in bounds.indices step 4) if (
            u >= bounds[i] && u <= bounds[i + 2] && v >= bounds[i + 1] && v <= bounds[i + 3]
        ) {
            rect = i
            break
        }
        if (rect < 0) return floatArrayOf(u, v)
        val x = u.coerceIn(0f, 1f) * columns
        val y = v.coerceIn(0f, 1f) * rows
        val col = kotlin.math.floor(x).toInt().coerceIn(0, columns - 1)
        val row = kotlin.math.floor(y).toInt().coerceIn(0, rows - 1)
        val fx = x - col
        val fy = y - row
        fun lookup(axis: Int): Float {
            fun p(dx: Int, dy: Int) = sourceUV[((row + dy) * (columns + 1) + col + dx) * 2 + axis]
            return (p(0, 0) * (1 - fx) + p(1, 0) * fx) * (1 - fy) +
                (p(0, 1) * (1 - fx) + p(1, 1) * fx) * fy
        }
        val wx =
            kotlin.math
                .sin(Math.PI * (u - bounds[rect]) / (bounds[rect + 2] - bounds[rect]))
                .toFloat()
        val wy =
            kotlin.math
                .sin(Math.PI * (v - bounds[rect + 1]) / (bounds[rect + 3] - bounds[rect + 1]))
                .toFloat()
        val weight = wx * wx * wy * wy
        val maxX = .04f * (bounds[rect + 2] - bounds[rect])
        val maxY = .04f * (bounds[rect + 3] - bounds[rect + 1])
        return floatArrayOf(
            u + (lookup(0) - u).coerceIn(-maxX, maxX) * weight,
            v + (lookup(1) - v).coerceIn(-maxY, maxY) * weight,
        )
    }

    /** The place on the surface that shows ([u], [v]) of the source, found by iteration. */
    fun inverse(u: Float, v: Float): FloatArray {
        var x = u
        var y = v
        for (i in 0 until 16) {
            val mapped = source(x, y)
            val dx = u - mapped[0]
            val dy = v - mapped[1]
            if (kotlin.math.abs(dx) + kotlin.math.abs(dy) < .0000001f) break
            x = (x + dx).coerceIn(0f, 1f)
            y = (y + dy).coerceIn(0f, 1f)
        }
        return floatArrayOf(x, y)
    }

    companion object {
        /**
         * A shift that straightens the picture of [mesh] around [focus], a flat monitor-local point
         * in scene units. [rects] lists the screens like [bounds]; [spacing] is the fraction by
         * which each one is shrunk. Nothing calls it at present.
         */
        fun create(
            mesh: MonitorMesh,
            focus: FloatArray,
            rects: FloatArray,
            spacing: Float,
        ): ViewProjection {
            val anchor = mesh.project(floatArrayOf(focus[0], focus[1], 0f), false)
            val normal = FloatArray(3) { (mesh.eye[it] - anchor[it]) / mesh.geometryRadius }
            val turn = cross3(mesh.normal, normal)
            val cosine = wideDot(mesh.normal, normal)
            fun transport(t: FloatArray): FloatArray {
                val a = cross3(turn, t)
                val b = cross3(turn, a)
                return FloatArray(3) { t[it] + a[it] + b[it] / (1 + cosine).coerceAtLeast(.001f) }
            }
            val tx = transport(mesh.tangentX)
            val ty = transport(mesh.tangentY)
            val uv = FloatArray(mesh.texCoords.size)
            for (i in 0 until uv.size / 2) {
                // The optional lookup map remains uniform even when sphere triangles adapt to
                // focus.
                val u = (i % (mesh.columns + 1)).toFloat() / mesh.columns
                val v = (i / (mesh.columns + 1)).toFloat() / mesh.rows
                val point =
                    mesh.project(
                        floatArrayOf((u - .5f) * mesh.width, (.5f - v) * mesh.height, 0f),
                        false,
                    )
                val ray = FloatArray(3) { (point[it] - mesh.eye[it]) / mesh.geometryRadius }
                val denominator = -wideDot(ray, normal)
                var dx = 0f
                var dy = 0f
                if (denominator > .3f) {
                    val x = focus[0] + wideDot(ray, tx) / (denominator * mesh.radiansPerMeter)
                    val y = focus[1] + wideDot(ray, ty) / (denominator * mesh.radiansPerMeter)
                    val ax = ((u - .5f) * mesh.width - focus[0]) * mesh.radiansPerMeter
                    val ay = ((.5f - v) * mesh.height - focus[1]) * mesh.radiansPerMeter
                    val falloff = kotlin.math.exp(-(ax * ax + ay * ay) / .5f)
                    // Correct only a local fraction; full gnomonic remapping looks planar.
                    dx = (x / mesh.width + .5f - u).coerceIn(-.04f, .04f) * .35f * falloff
                    dy = (.5f - y / mesh.height - v).coerceIn(-.04f, .04f) * .35f * falloff
                }
                uv[i * 2] = (u + dx).coerceIn(0f, 1f)
                uv[i * 2 + 1] = (v + dy).coerceIn(0f, 1f)
            }
            val bounds = FloatArray(rects.size)
            for (i in rects.indices step 4) {
                val cx = (rects[i] + rects[i + 2]) * .5f
                val cy = (rects[i + 1] + rects[i + 3]) * .5f
                val scale = 1 - spacing
                bounds[i] = cx + (rects[i] - cx) * scale
                bounds[i + 1] = cy + (rects[i + 1] - cy) * scale
                bounds[i + 2] = cx + (rects[i + 2] - cx) * scale
                bounds[i + 3] = cy + (rects[i + 3] - cy) * scale
            }
            return ViewProjection(mesh.columns, mesh.rows, uv, bounds)
        }
    }
}
