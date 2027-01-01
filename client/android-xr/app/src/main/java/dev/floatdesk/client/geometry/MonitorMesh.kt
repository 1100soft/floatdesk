package dev.floatdesk.client.geometry

import kotlin.math.sqrt

/**
 * How a crop that is not centered lies on the mesh it was cut from. Its own space has the origin in
 * the middle of the crop, which shows the flat point [center] of that mesh.
 */
internal interface CropPlacement {
    val center: FloatArray

    /** A point of the full mesh's space in the crop's own space. */
    fun toCrop(point: FloatArray): FloatArray

    /** The inverse of [toCrop]. */
    fun toBase(point: FloatArray): FloatArray

    /** The same placement after all lengths were multiplied by [factor]. */
    fun scaled(factor: Float): CropPlacement
}

/**
 * The surface one image is drawn on: part of a sphere around the viewer, or a plane.
 *
 * Two coordinate systems describe a place on the image, and every function in this package names
 * the one it uses.
 * - Monitor-local space has its origin at the center of the flat image, x to the image's right, y
 *   to its top and z toward its front. The monitor's pose places it, so its axes follow the image
 *   and never the room. Lengths are scene units, the same as [width], [height] and [eye].
 * - Image coordinates (u, v) run from 0 to 1, from the image's left edge and from its top edge.
 *
 * A flat point is the monitor-local position (x, y, 0) a pixel would have on the flat image.
 * [project] takes it to the surface and [unproject] takes it back.
 *
 * [focus] is the flat point the image is centered on. With it, distance from the focus becomes
 * angle around the viewer, so lines through the focus stay straight. Without it, the grid has equal
 * edges. [center] is the flat point that lies on the sphere, which fixes the radius.
 * [minimumGeometryRadius] pushes the triangles out along the view rays until none of them comes
 * closer to the eye. [nativeBase] is the retained canvas this mesh reuses: a scaled copy of its
 * triangles, or with [sphericalAperture] a crop of them, centered unless it has a [placement].
 */
internal class MonitorMesh(
    val width: Float,
    val height: Float,
    val eye: FloatArray,
    val columns: Int = 64,
    val rows: Int = 40,
    focus: FloatArray? = null,
    val center: FloatArray = floatArrayOf(0f, 0f, 0f),
    val planar: Boolean = false,
    private val minimumGeometryRadius: Float = 0f,
    private val nativeBase: MonitorMesh? = null,
    private val sphericalAperture: Boolean = false,
    private val placement: CropPlacement? = null,
) {
    /** Distance from the eye to [center], in scene units. */
    val radius =
        sqrt(
                (0..2).sumOf {
                    val d = eye[it] - center[it]
                    (d * d).toDouble()
                }
            )
            .toFloat()

    /** Monitor-local unit direction from [center] to the eye. */
    val normal = FloatArray(3) { (eye[it] - center[it]) / radius }
    private val normalXY = normal[0].toDouble() * normal[0] + normal[1].toDouble() * normal[1]
    // Equivalent to 1/(1+n.z), but stable when n.z rounds to -1 near the back pole.
    private val tangentFactor =
        if (normal[2] < 0f && normalXY > 0.0) (1.0 - normal[2]) / normalXY
        else 1.0 / (1.0 + normal[2])

    /** Monitor-local unit direction along the sphere at [center] toward the image's right. */
    val tangentX =
        if (normalXY == 0.0 && normal[2] < 0f) floatArrayOf(-1f, 0f, 0f)
        else
            floatArrayOf(
                (1.0 - normal[0].toDouble() * normal[0] * tangentFactor).toFloat(),
                (-normal[0].toDouble() * normal[1] * tangentFactor).toFloat(),
                -normal[0],
            )

    /** Monitor-local unit direction along the sphere at [center] toward the image's top. */
    val tangentY =
        if (normalXY == 0.0 && normal[2] < 0f) floatArrayOf(0f, 1f, 0f)
        else
            floatArrayOf(
                (-normal[0].toDouble() * normal[1] * tangentFactor).toFloat(),
                (1.0 - normal[1].toDouble() * normal[1] * tangentFactor).toFloat(),
                -normal[1],
            )

    /** [normal], [tangentX] and [tangentY] carried along the sphere from [center] to the focus. */
    var frameNormal = normal
        private set

    var frameTangentX = tangentX
        private set

    var frameTangentY = tangentY
        private set

    /**
     * Angle at the eye, in radians, for one scene unit on the flat image. The local angular scale
     * is preserved; only the far periphery is compressed before the antipode.
     */
    val radiansPerMeter =
        if (focus == null) minOf(1f / radius, 2.2f / sqrt(width * width + height * height))
        else 1f / radius
    val focus = focus?.copyOf()

    /**
     * Optional shift of the picture inside the unchanged surface, in image coordinates. [project]
     * and [unproject] follow it unless told otherwise. Nothing sets it at present.
     */
    var projection: ViewProjection? = null

    /**
     * Image coordinates of the grid lines along one side. They concentrate around the viewed
     * region, rather than letting a huge uniform cell become a chord through the viewer's near
     * space. [extent] and [focus] are flat lengths in scene units.
     */
    private fun sourceGrid(extent: Float, focus: Float, count: Int): FloatArray {
        if (this.focus == null || extent / radius <= 4f)
            return FloatArray(count + 1) { it.toFloat() / count }
        val low = kotlin.math.asinh((-.5 * extent - focus) / radius)
        val high = kotlin.math.asinh((.5 * extent - focus) / radius)
        return FloatArray(count + 1) { i ->
            when (i) {
                0 -> 0f
                count -> 1f
                else ->
                    ((focus + radius * kotlin.math.sinh(low + (high - low) * i / count)) / extent +
                            .5)
                        .toFloat()
                        .coerceIn(0f, 1f)
            }
        }
    }

    private val horizontalGrid = sourceGrid(width, this.focus?.get(0) ?: 0f, columns)
    private val verticalGrid = sourceGrid(height, -(this.focus?.get(1) ?: 0f), rows)

    /**
     * Vertices in monitor-local space, x, y and z in turn, row by row from the image's top left.
     */
    val positions = FloatArray((columns + 1) * (rows + 1) * 3)

    /** Image coordinates of the vertices, u and v in turn. */
    val texCoords = FloatArray((columns + 1) * (rows + 1) * 2)

    /** [texCoords] with v measured from the bottom edge, as the native video surface expects. */
    val videoTexCoords: FloatArray
        get() =
            FloatArray(texCoords.size) { if (it % 2 == 1) 1f - texCoords[it] else texCoords[it] }

    val indices = IntArray(columns * rows * 6)
    private val nativeScaleX = nativeBase?.let { width / it.width } ?: 1f
    private val nativeScaleY = nativeBase?.let { height / it.height } ?: 1f

    /**
     * Distance from the eye to the vertices of a sphere, in scene units. A stretched canvas has its
     * largest one here.
     */
    var geometryRadius = radius
        private set

    /**
     * Conservative distance in scene units from the eye to the actual triangle chords, which can
     * cut inside the sphere.
     */
    val innerRadius: Float by lazy { chordInnerRadius() }

    /** For aiming, see [meshRayHit]. */
    val blocks: MeshBlocks by lazy { MeshBlocks(positions, columns, rows) }

    /**
     * Monitor-local bounding box of the native canvas, as its lowest and highest corner. A retained
     * aperture masks the canvas in the compositor. Its native bounding box still spans every
     * triangle in the retained canvas.
     */
    private val canvasBounds: Pair<FloatArray, FloatArray> by lazy {
        if (sphericalAperture) requireNotNull(nativeBase).canvasBounds
        else {
            val low = FloatArray(3) { Float.POSITIVE_INFINITY }
            val high = FloatArray(3) { Float.NEGATIVE_INFINITY }
            for (i in positions.indices) {
                val axis = i % 3
                low[axis] = minOf(low[axis], positions[i])
                high[axis] = maxOf(high[axis], positions[i])
            }
            low to high
        }
    }

    init {
        require(
            width > 0f &&
                height > 0f &&
                width.isFinite() &&
                height.isFinite() &&
                radius > 0f &&
                radius.isFinite() &&
                eye.size == 3 &&
                eye.all { it.isFinite() } &&
                columns > 0 &&
                rows > 0 &&
                columns % 2 == 0 &&
                rows % 2 == 0
        )
        val viewed = this.focus
        if (planar) fillPlane()
        else if (viewed == null) fillEqualEdgeSphere()
        else {
            require(viewed.size == 2 && viewed.all { it.isFinite() })
            turnFrameToFocus(viewed)
            fillGeodesicSphere(viewed)
        }
        fillIndices()
        if (!planar) pushOutsideMinimumRadius()
        nativeBase?.let { if (sphericalAperture) followCanvasCrop(it) else followScaledCanvas(it) }
    }

    /** Every fourth vertex around the edge in monitor-local space, clockwise from the top left. */
    val outline: List<FloatArray> = buildList {
        for (col in 0 until columns step 4) add(vertex(0, col))
        for (row in 0 until rows step 4) add(vertex(row, columns))
        for (col in columns downTo 1 step 4) add(vertex(rows, col))
        for (row in rows downTo 1 step 4) add(vertex(row, 0))
    }

    private fun vertex(row: Int, col: Int) =
        positions.copyOfRange(
            (row * (columns + 1) + col) * 3,
            (row * (columns + 1) + col) * 3 + 3,
        )

    private fun fillPlane() {
        for (row in 0..rows) for (col in 0..columns) {
            val flat =
                floatArrayOf(
                    (horizontalGrid[col] - .5f) * width,
                    (.5f - verticalGrid[row]) * height,
                    0f,
                )
            val vertex = row * (columns + 1) + col
            texCoords[vertex * 2] = horizontalGrid[col]
            texCoords[vertex * 2 + 1] = verticalGrid[row]
            for (axis in 0..2) positions[vertex * 3 + axis] = flat[axis]
        }
    }

    /** Mirror one quarter of the equal-edge grid into the four quadrants around [center]. */
    private fun fillEqualEdgeSphere() {
        val halfX = columns / 2
        val halfY = rows / 2
        val quarter =
            equalEdgeQuarter(
                halfX,
                halfY,
                (width * radiansPerMeter / columns).toDouble(),
                (height * radiansPerMeter / rows).toDouble(),
            )
        for (row in 0..rows) for (col in 0..columns) {
            val x = col - halfX
            val y = halfY - row
            val direction = quarter[kotlin.math.abs(y) * (halfX + 1) + kotlin.math.abs(x)]
            val vx = direction[0].toFloat() * (if (x < 0) -1f else 1f)
            val vy = direction[1].toFloat() * (if (y < 0) -1f else 1f)
            val vz = direction[2].toFloat()
            val vertex = row * (columns + 1) + col
            for (axis in 0..2) positions[vertex * 3 + axis] =
                eye[axis] + radius * (vx * tangentX[axis] + vy * tangentY[axis] + vz * normal[axis])
            texCoords[vertex * 2] = col.toFloat() / columns
            texCoords[vertex * 2 + 1] = row.toFloat() / rows
        }
    }

    /**
     * Carry the frame at [center] along the sphere to the flat point [focus]. That point stays on
     * the reference sphere, so changing focus does not chase itself.
     */
    private fun turnFrameToFocus(focus: FloatArray) {
        val x = (focus[0] - center[0]) * radiansPerMeter
        val y = (focus[1] - center[1]) * radiansPerMeter
        val sourceLength = sqrt(x * x + y * y)
        val angle = compressedAngle(sourceLength)
        val cosine = kotlin.math.cos(angle)
        val sine = kotlin.math.sin(angle)
        val sinc = if (angle < .00001f) 1f else sine / sourceLength
        val anchor =
            FloatArray(3) {
                eye[it] +
                    radius * (-cosine * normal[it] + sinc * (x * tangentX[it] + y * tangentY[it]))
            }
        val turned = FloatArray(3) { (eye[it] - anchor[it]) / radius }
        val turn = cross3(normal, turned)
        val turnLength = wideLength(turn)
        fun transport(t: FloatArray): FloatArray {
            if (turnLength < .000001f) return t.copyOf()
            val axis = FloatArray(3) { turn[it] / turnLength }
            val perpendicular = cross3(axis, t)
            val parallel = wideDot(axis, t)
            return FloatArray(3) {
                t[it] * cosine + perpendicular[it] * sine + axis[it] * parallel * (1f - cosine)
            }
        }
        frameNormal = turned
        frameTangentX = transport(tangentX)
        frameTangentY = transport(tangentY)
    }

    /**
     * Spherical exponential map: angular distance from the flat point [focus] is preserved, and it
     * is valid up to its antipodal cut. Only the axes through the viewed point are great circles;
     * peripheral curvature remains.
     */
    private fun fillGeodesicSphere(focus: FloatArray) {
        val n = frameNormal
        val tx = frameTangentX
        val ty = frameTangentY
        for (row in 0..rows) for (col in 0..columns) {
            val x = ((horizontalGrid[col] - .5f) * width - focus[0]) * radiansPerMeter
            val y = ((.5f - verticalGrid[row]) * height - focus[1]) * radiansPerMeter
            val sourceLength = sqrt(x * x + y * y)
            val angle = compressedAngle(sourceLength)
            val sinc = if (sourceLength < .00001f) 1f else kotlin.math.sin(angle) / sourceLength
            val cosine = kotlin.math.cos(angle)
            val vertex = row * (columns + 1) + col
            texCoords[vertex * 2] = horizontalGrid[col]
            texCoords[vertex * 2 + 1] = verticalGrid[row]
            for (axis in 0..2) positions[vertex * 3 + axis] =
                eye[axis] + radius * (-cosine * n[axis] + sinc * (x * tx[axis] + y * ty[axis]))
        }
    }

    /** Two triangles for each grid cell, split from its top right to its bottom left corner. */
    private fun fillIndices() {
        var offset = 0
        for (row in 0 until rows) for (col in 0 until columns) {
            val a = row * (columns + 1) + col
            for (index in
                intArrayOf(
                    a,
                    a + columns + 1,
                    a + 1,
                    a + 1,
                    a + columns + 1,
                    a + columns + 2,
                )) indices[offset++] = index
        }
    }

    /** Move the vertices out along the view rays until no triangle is nearer than the minimum. */
    private fun pushOutsideMinimumRadius() {
        if (!minimumGeometryRadius.isFinite() || minimumGeometryRadius <= 0f) return
        val inner = chordInnerRadius()
        // The range also rejects NaN, which would otherwise spread to every vertex.
        if (inner !in 0f..<minimumGeometryRadius || inner == 0f) return
        val scale = minimumGeometryRadius / inner
        geometryRadius = radius * scale
        for (i in positions.indices) {
            val origin = eye[i % 3]
            positions[i] = origin + (positions[i] - origin) * scale
        }
    }

    /** Put the vertices on the triangles of [base] at the same pixels of its centered crop. */
    private fun followCanvasCrop(base: MonitorMesh) {
        for (i in 0 until positions.size / 3) {
            val point =
                base.project(
                    floatArrayOf(
                        (texCoords[i * 2] - .5f) * width + (placement?.center?.get(0) ?: 0f),
                        (.5f - texCoords[i * 2 + 1]) * height + (placement?.center?.get(1) ?: 0f),
                        0f,
                    ),
                    onTriangles = true,
                )
            (placement?.toCrop(point) ?: point).copyInto(positions, i * 3)
        }
        geometryRadius = base.geometryRadius
    }

    /** Take the vertices of [base], stretched along the image's axes to this flat size. */
    private fun followScaledCanvas(base: MonitorMesh) {
        for (i in positions.indices) positions[i] =
            base.positions[i] *
                when (i % 3) {
                    0 -> nativeScaleX
                    1 -> nativeScaleY
                    else -> 1f
                }
        base.texCoords.copyInto(texCoords)
        geometryRadius = base.geometryRadius * maxOf(nativeScaleX, nativeScaleY, 1f)
    }

    /** [innerRadius] for the current vertices, in scene units. */
    private fun chordInnerRadius(): Float {
        nativeBase?.let { base ->
            // An aperture clips pixels on the retained triangles. Its denser
            // logical sampling does not move those chords outward.
            return if (sphericalAperture) base.innerRadius
            else base.innerRadius * minOf(nativeScaleX, nativeScaleY, 1f)
        }

        var longestSquared = 0f
        for (i in indices.indices step 3) for (edge in 0..2) {
            val a = indices[i + edge] * 3
            val b = indices[i + (edge + 1) % 3] * 3
            val x = positions[a] - positions[b]
            val y = positions[a + 1] - positions[b + 1]
            val z = positions[a + 2] - positions[b + 2]
            longestSquared = maxOf(longestSquared, x * x + y * y + z * z)
        }
        return sqrt((geometryRadius * geometryRadius - longestSquared / 3f).coerceAtLeast(0f))
    }

    /**
     * Distance in scene units from the monitor-local [point] to the bounding box of the whole
     * native canvas, including the part an aperture hides.
     */
    fun canvasNearDistance(point: FloatArray): Float {
        if (placement != null)
            return requireNotNull(nativeBase).canvasNearDistance(placement.toBase(point))
        val (low, high) = canvasBounds
        return sqrt(
                point.indices.sumOf { axis ->
                    val delta = point[axis] - point[axis].coerceIn(low[axis], high[axis])
                    (delta * delta).toDouble()
                }
            )
            .toFloat()
    }

    /**
     * This mesh with every monitor-local length multiplied by [factor], matching a uniform
     * SceneCore scale on its surface.
     */
    fun uniformlyScaled(factor: Float): MonitorMesh {
        if (factor == 1f) return this
        val base = nativeBase?.uniformlyScaled(factor)
        return MonitorMesh(
            width * factor,
            height * factor,
            FloatArray(3) { eye[it] * factor },
            columns,
            rows,
            focus?.let { FloatArray(it.size) { i -> it[i] * factor } },
            FloatArray(3) { center[it] * factor },
            planar,
            minimumGeometryRadius * factor,
            base,
            sphericalAperture,
            placement?.scaled(factor),
        )
    }

    /** The retained canvas stretched to a flat size of [width] by [height] scene units. */
    fun forPaneExtent(width: Float, height: Float): MonitorMesh {
        val base = nativeBase ?: this
        if (base.width == width && base.height == height) return base
        return MonitorMesh(
            width,
            height,
            floatArrayOf(
                base.eye[0] * width / base.width,
                base.eye[1] * height / base.height,
                base.eye[2],
            ),
            base.columns,
            base.rows,
            planar = base.planar,
            nativeBase = base,
        )
    }

    /**
     * Logical hit geometry for a centered crop of a retained spherical video surface. [width] and
     * [height] are the crop's flat size in scene units.
     */
    fun forSphericalAperture(width: Float, height: Float): MonitorMesh {
        if (this.width == width && this.height == height) return this
        return MonitorMesh(
            width,
            height,
            eye,
            columns,
            rows,
            nativeBase = this,
            sphericalAperture = true,
        )
    }

    /**
     * The monitor-local surface point showing the flat point [flat], in scene units. Pixels are
     * interpolated on the same triangles the video uses. The result is then moved along its view
     * ray to the sphere, or left on the triangle with [onTriangles]. [applyProjection] follows
     * [projection].
     */
    fun project(
        flat: FloatArray,
        applyProjection: Boolean = true,
        onTriangles: Boolean = false,
    ): FloatArray {
        nativeBase
            ?.takeUnless { sphericalAperture }
            ?.let { base ->
                val p =
                    base.project(
                        floatArrayOf(flat[0] / nativeScaleX, flat[1] / nativeScaleY, 0f),
                        applyProjection,
                        onTriangles,
                    )
                return floatArrayOf(p[0] * nativeScaleX, p[1] * nativeScaleY, p[2])
            }
        val shift = projection
        if (applyProjection && shift != null) {
            val uv = shift.inverse(flat[0] / width + .5f, .5f - flat[1] / height)
            return project(
                floatArrayOf((uv[0] - .5f) * width, (.5f - uv[1]) * height, 0f),
                false,
                onTriangles,
            )
        }
        val u = flat[0] / width + .5f
        val v = .5f - flat[1] / height
        val col = gridCell(horizontalGrid, u)
        val row = gridCell(verticalGrid, v)
        val x = (u - horizontalGrid[col]) / (horizontalGrid[col + 1] - horizontalGrid[col])
        val y = (v - verticalGrid[row]) / (verticalGrid[row + 1] - verticalGrid[row])
        val a = row * (columns + 1) + col
        val verts =
            if (x + y <= 1f) intArrayOf(a, a + columns + 1, a + 1)
            else intArrayOf(a + 1, a + columns + 1, a + columns + 2)
        val weights =
            if (x + y <= 1f) floatArrayOf(1f - x - y, y, x)
            else floatArrayOf(1f - y, 1f - x, x + y - 1f)
        val direction =
            FloatArray(3) { axis ->
                (0..2)
                    .sumOf { (positions[verts[it] * 3 + axis] * weights[it]).toDouble() }
                    .toFloat() - eye[axis]
            }
        if (onTriangles || planar) return FloatArray(3) { eye[it] + direction[it] }
        val length = wideLength(direction)
        return FloatArray(3) { eye[it] + direction[it] * geometryRadius / length }
    }

    /**
     * The flat point seen along the view ray through the monitor-local [hit], in scene units, or
     * null when the ray misses the image. This inverts the actual texture triangles, so curved ray
     * contacts retain their exact image pixels. [applyProjection] follows [projection].
     */
    fun unproject(hit: FloatArray, applyProjection: Boolean = true): FloatArray? {
        val direction = FloatArray(3) { hit[it] - eye[it] }
        // Most hits need only the few triangles surrounding the nearest vertex.
        val nearest = nearestVertex(hit)
        val nearRow = nearest / (columns + 1)
        val nearCol = nearest % (columns + 1)
        for (row in
            (nearRow - 1).coerceAtLeast(0)..(nearRow + 1).coerceAtMost(rows - 1)) for (col in
            (nearCol - 1).coerceAtLeast(0)..(nearCol + 1).coerceAtMost(columns - 1)) {
            val a = row * (columns + 1) + col
            flatPointOnTriangle(direction, a, a + columns + 1, a + 1, applyProjection)?.let {
                return it
            }
            flatPointOnTriangle(direction, a + 1, a + columns + 1, a + columns + 2, applyProjection)
                ?.let {
                    return it
                }
        }
        for (i in indices.indices step 3) flatPointOnTriangle(
                direction,
                indices[i],
                indices[i + 1],
                indices[i + 2],
                applyProjection,
            )
            ?.let {
                return it
            }
        return null
    }

    /** Index of the vertex closest to the monitor-local [hit]. */
    private fun nearestVertex(hit: FloatArray): Int {
        var nearest = 0
        var best = Float.POSITIVE_INFINITY
        for (i in 0 until positions.size / 3) {
            val dx = positions[i * 3] - hit[0]
            val dy = positions[i * 3 + 1] - hit[1]
            val dz = positions[i * 3 + 2] - hit[2]
            val distance = dx * dx + dy * dy + dz * dz
            if (distance < best) {
                best = distance
                nearest = i
            }
        }
        return nearest
    }

    /** Flat point where the ray from the eye along [direction] crosses one triangle, or null. */
    private fun flatPointOnTriangle(
        direction: FloatArray,
        i0: Int,
        i1: Int,
        i2: Int,
        applyProjection: Boolean,
    ): FloatArray? {
        val e1x = positions[i1 * 3] - positions[i0 * 3]
        val e1y = positions[i1 * 3 + 1] - positions[i0 * 3 + 1]
        val e1z = positions[i1 * 3 + 2] - positions[i0 * 3 + 2]
        val e2x = positions[i2 * 3] - positions[i0 * 3]
        val e2y = positions[i2 * 3 + 1] - positions[i0 * 3 + 1]
        val e2z = positions[i2 * 3 + 2] - positions[i0 * 3 + 2]
        val px = direction[1] * e2z - direction[2] * e2y
        val py = direction[2] * e2x - direction[0] * e2z
        val pz = direction[0] * e2y - direction[1] * e2x
        val determinant = e1x * px + e1y * py + e1z * pz
        if (kotlin.math.abs(determinant) < 1e-12f) return null
        val tx = eye[0] - positions[i0 * 3]
        val ty = eye[1] - positions[i0 * 3 + 1]
        val tz = eye[2] - positions[i0 * 3 + 2]
        val u = (tx * px + ty * py + tz * pz) / determinant
        if (u < -.0001f || u > 1.0001f) return null
        val qx = ty * e1z - tz * e1y
        val qy = tz * e1x - tx * e1z
        val qz = tx * e1y - ty * e1x
        val v = (direction[0] * qx + direction[1] * qy + direction[2] * qz) / determinant
        if (v < -.0001f || u + v > 1.0001f || (e2x * qx + e2y * qy + e2z * qz) / determinant <= 0f)
            return null
        val imageU =
            texCoords[i0 * 2] * (1f - u - v) + texCoords[i1 * 2] * u + texCoords[i2 * 2] * v
        val imageV =
            texCoords[i0 * 2 + 1] * (1f - u - v) +
                texCoords[i1 * 2 + 1] * u +
                texCoords[i2 * 2 + 1] * v
        val uv = if (applyProjection) projection?.source(imageU, imageV) else null
        return floatArrayOf(
            ((uv?.get(0) ?: imageU) - .5f) * width,
            (.5f - (uv?.get(1) ?: imageV)) * height,
            0f,
        )
    }
}

/**
 * The sphere for a desktop of [width] by [height] scene units, the same for presentation and for
 * calculating its footprint in the layout.
 *
 * [eye], [center] and the focus are monitor-local, in scene units. The flat point [center] lies on
 * the sphere, and the grid is finest around the focus. No triangle comes nearer to the eye than
 * [minimumRadius].
 */
internal fun desktopSphericalMesh(
    width: Float,
    height: Float,
    eye: FloatArray,
    center: FloatArray,
    minimumRadius: Float,
    focusX: Float = center[0],
    focusY: Float = center[1],
): MonitorMesh =
    MonitorMesh(
        width,
        height,
        eye,
        columns = 32,
        rows = 20,
        center = center,
        focus = floatArrayOf(focusX, focusY),
        minimumGeometryRadius = minimumRadius,
    )

/** Angle in radians up to which distance on the flat image keeps its scale on the sphere. */
private const val UNCOMPRESSED_ANGLE = 1.5f

/** Range in radians for everything farther out. It ends just short of the antipode. */
private val COMPRESSED_SPAN = Math.PI.toFloat() - .01f - UNCOMPRESSED_ANGLE

/**
 * Angle at the eye, in radians, for a point at [flatAngle] radians from the focus on an unlimited
 * image. Far points move closer together, so none reaches the antipode, where the image would fold.
 */
internal fun compressedAngle(flatAngle: Float): Float =
    if (flatAngle <= UNCOMPRESSED_ANGLE) flatAngle
    else
        UNCOMPRESSED_ANGLE +
            COMPRESSED_SPAN *
                (1f - kotlin.math.exp(-(flatAngle - UNCOMPRESSED_ANGLE) / COMPRESSED_SPAN))

/** The inverse of [compressedAngle]. Angles beyond its range give a large finite value. */
internal fun expandedAngle(angle: Float): Float =
    if (angle <= UNCOMPRESSED_ANGLE) angle
    else
        UNCOMPRESSED_ANGLE -
            COMPRESSED_SPAN *
                kotlin.math.ln(
                    (1f - (angle - UNCOMPRESSED_ANGLE) / COMPRESSED_SPAN).coerceAtLeast(.000001f)
                )

/** Index of the cell in the ascending [grid] of image coordinates that contains [value]. */
private fun gridCell(grid: FloatArray, value: Float): Int {
    var lo = 0
    var hi = grid.lastIndex
    while (hi - lo > 1) {
        val mid = (lo + hi) / 2
        if (grid[mid] <= value) lo = mid else hi = mid
    }
    return lo.coerceAtMost(grid.lastIndex - 1)
}

/**
 * One quarter of a grid on the unit sphere whose cells have equal edges, [stepX] and [stepY]
 * radians long. The directions are relative to the eye: x and y along the image's right and top at
 * the center, and z back toward the eye. They are stored row by row from the center outward, with
 * [halfX] + 1 in each row.
 */
private fun equalEdgeQuarter(
    halfX: Int,
    halfY: Int,
    stepX: Double,
    stepY: Double,
): Array<DoubleArray> {
    val cosineX = kotlin.math.cos(stepX)
    val cosineY = kotlin.math.cos(stepY)
    val quarter = Array((halfX + 1) * (halfY + 1)) { DoubleArray(3) }
    fun q(x: Int, y: Int) = quarter[y * (halfX + 1) + x]
    fun dot(a: DoubleArray, b: DoubleArray) = (0..2).sumOf { a[it] * b[it] }
    fun unit(v: DoubleArray): DoubleArray {
        val length = sqrt(dot(v, v))
        return DoubleArray(3) { v[it] / length }
    }
    for (x in 0..halfX) quarter[x] =
        doubleArrayOf(kotlin.math.sin(x * stepX), 0.0, -kotlin.math.cos(x * stepX))
    for (y in 0..halfY) quarter[y * (halfX + 1)] =
        doubleArrayOf(0.0, kotlin.math.sin(y * stepY), -kotlin.math.cos(y * stepY))
    for (y in 1..halfY) for (x in 1..halfX) {
        val left = q(x - 1, y)
        val above = q(x, y - 1)
        val diagonal = q(x - 1, y - 1)
        val c = dot(left, above)
        val denominator = 1.0 - c * c
        val a = (cosineX - c * cosineY) / denominator
        val b = (cosineY - c * cosineX) / denominator
        val base = DoubleArray(3) { a * left[it] + b * above[it] }
        val perpendicular =
            unit(
                doubleArrayOf(
                    left[1] * above[2] - left[2] * above[1],
                    left[2] * above[0] - left[0] * above[2],
                    left[0] * above[1] - left[1] * above[0],
                )
            )
        val expected = DoubleArray(3) { left[it] + above[it] - diagonal[it] - base[it] }
        val sign = if (dot(expected, perpendicular) >= 0) 1.0 else -1.0
        val heightSquared = 1.0 - dot(base, base)
        check(heightSquared >= -1e-7) { "Angular mesh folded" }
        quarter[y * (halfX + 1) + x] =
            unit(
                DoubleArray(3) {
                    base[it] + sign * sqrt(heightSquared.coerceAtLeast(0.0)) * perpendicular[it]
                }
            )
    }
    return quarter
}
