#!/usr/bin/env python3
"""Pan and zoom pinches, the gaze check they share with Hand Mouse, and the framing they produce."""

from kotlin_harness import production, run_check


# The rest of the file moves panes, which would bring in half of the client.
lateral_hand_delta = (
    "internal fun lateralHandDelta("
    + production("MagnifierDrag.kt")
    .split("internal fun lateralHandDelta(", 1)[1]
    .split("/**", 1)[0]
)

code = (
    production(
        "MonitorMesh.kt",
        "MeshBlocks.kt",
        "VectorMath.kt",
        "ViewProjection.kt",
        "ViewerGeometry.kt",
        "PoseMath.kt",
        "PointerControl.kt",
        "PinchPolicy.kt",
        "MouseGestures.kt",
        "ViewGestureSettings.kt",
        "ViewGestures.kt",
        "FistGesture.kt",
        "GazeCheck.kt",
        "WorkspaceModel.kt",
        "DeskLayout.kt",
        "ViewLayers.kt",
        "WorkspacePlacement.kt",
        "OriginTransforms.kt",
        "LayoutRecords.kt",
        "VideoGeometry.kt",
        "ViewFraming.kt",
        "CanvasFit.kt",
    )
    + lateral_hand_delta
    + """
private val Open = FingerPinch(.07f, .07f, FloatArray(3))

private fun index(x: Float = 0f) = FingerPinch(.005f, .07f, floatArrayOf(x, 0f, 0f))

private fun middle(x: Float = 0f) = FingerPinch(.07f, .005f, floatArrayOf(x, 0f, 0f))

/** A ring pinch. The others are as far away as in the recordings, unless given. */
private fun ring(x: Float = 0f, at: Float = .02f, index: Float = .09f, middle: Float = .08f) =
    FingerPinch(index, middle, floatArrayOf(x, 0f, 0f), ringMetres = at)

private val AllFingers = ViewFinger.entries.toSet()

/** Feeds samples of the right hand to a recognizer, 10 ms apart unless a time is given. */
private class Hand {
    val gestures = ViewGestures()
    var now = 0L
    var asked = 0

    fun step(
        sample: FingerPinch?,
        after: Long = 10,
        enabled: Boolean = true,
        allowed: Boolean = true,
        other: FingerPinch? = null,
        indexZooms: Boolean = false,
        fingers: Set<ViewFinger> = AllFingers,
    ): ViewGestureEvent {
        now += after
        val samples = buildMap {
            sample?.let { put("RIGHT", it) }
            other?.let { put("LEFT", it) }
        }
        return gestures.update(now, if (enabled) fingers else emptySet(), samples, indexZooms) {
            asked++
            allowed
        }
    }
}

private fun checkRecognizer() {
    val none = ViewGestureEvent.NONE
    val ended = ViewGestureEvent.ENDED
    val started = ViewGestureEvent.STARTED
    Hand().run {
        check(step(index()) == none && gestures.hold == null) { "a pinch must be seen open first" }
        step(Open)
        check(step(index()) == started && gestures.hold!!.kind == ViewGestureKind.PAN)
        check(step(index(.007f)) == none && !gestures.hold!!.moving)
        check(step(index(.009f)) == none && gestures.hold!!.moving)
        // Single open or missing samples do not end a moving gesture, but they never close it.
        check(step(Open) == none && !gestures.closes(gestures.hold!!, Open))
        check(step(null, 50) == none && step(index(.02f)) == none)
        check(step(Open) == none && step(Open, 119) == none && step(Open, 1) == ended)
        check(gestures.hold == null)
        // A still index pinch does nothing.
        check(step(index()) == started && step(Open) == ended)
    }
    Hand().run {
        step(Open)
        check(step(middle()) == started && gestures.hold!!.kind == ViewGestureKind.ZOOM)
        check(step(Open, 200) == ViewGestureEvent.TAPPED)
        step(middle())
        check(step(Open, 351) == ended) { "a long still pinch is not a tap" }
        step(middle())
        step(middle(.02f))
        check(step(Open, 20) == none && step(Open, 120) == ended) { "a moved pinch is not a tap" }
        step(middle())
        check(step(null) == ended) { "losing the hand is not a tap" }
    }
    Hand().run {
        step(Open)
        val before = asked
        check(step(index(), allowed = false) == none && asked == before + 1)
        repeat(20) { check(step(index(it * .01f)) == none && asked == before + 1) }
        step(Open)
        check(step(index()) == started) { "a refused pinch works again after it opened" }
        check(step(index(.02f), enabled = false) == ended)
        check(step(index(.03f)) == none) { "a cancelled pinch does not resume" }
        step(Open)
        step(index())
        gestures.cancel()
        check(gestures.hold == null && step(index()) == none)
    }
    Hand().run {
        step(Open)
        step(middle())
        check(step(FingerPinch(.005f, .005f, FloatArray(3)), 30) == ended) { "a chord is a middle click" }
        check(step(middle()) == none && gestures.hold == null)
        step(Open, other = Open)
        step(index(), other = Open)
        step(index(.02f), other = index())
        check(gestures.hold!!.side == "RIGHT" && gestures.hold!!.moving)
        step(Open, 10, other = index())
        check(step(Open, 120, other = index()) == ended)
        check(step(Open, other = index()) == none) { "a second pinch must not take over" }
    }
}

/** With the setting an index pinch pans and zooms, and the middle pinch keeps its meaning. */
private fun checkIndexZoom() {
    Hand().run {
        fun next(sample: FingerPinch, after: Long = 10) = step(sample, after, indexZooms = true)
        next(Open)
        next(index())
        next(index(.007f))
        check(!gestures.hold!!.moving)
        next(index(.009f))
        val hold = gestures.hold!!
        check(hold.moving && hold.kind == ViewGestureKind.PAN_AND_ZOOM && hold.finger == ViewFinger.INDEX)
        check(gestures.closes(hold, index()) && !gestures.closes(hold, middle()))
        check(next(Open, 20) == ViewGestureEvent.NONE && next(Open, 120) == ViewGestureEvent.ENDED)
        next(index())
        check(next(Open) == ViewGestureEvent.ENDED) { "a still index pinch must not restore the view" }
        next(middle())
        check(gestures.hold!!.kind == ViewGestureKind.ZOOM)
        check(next(Open) == ViewGestureEvent.TAPPED)
    }
}

/** The ring finger alone pans and zooms. It often comes along with other fingers, which means nothing. */
private fun checkRing() {
    val none = ViewGestureEvent.NONE
    val started = ViewGestureEvent.STARTED
    val ringOnly = setOf(ViewFinger.RING)
    Hand().run {
        step(Open)
        check(step(ring(), fingers = ringOnly) == started)
        val hold = gestures.hold!!
        check(hold.finger == ViewFinger.RING && hold.kind == ViewGestureKind.PAN_AND_ZOOM)
        step(ring(.02f), fingers = ringOnly)
        check(gestures.hold!!.moving)
        // Once held, the other fingers may relax.
        check(step(ring(.03f, index = .03f, middle = .03f), 200, fingers = ringOnly) == none)
        check(gestures.closes(gestures.hold!!, ring()) && !gestures.closes(gestures.hold!!, Open))
        check(step(ring(.03f)) == none && step(Open, fingers = AllFingers - ViewFinger.RING) == ViewGestureEvent.ENDED)
        check(step(ring()) == started && step(Open, 200) == ViewGestureEvent.TAPPED)
        check(step(index(), fingers = ringOnly) == none && step(Open) == none)
        check(step(middle(), fingers = ringOnly) == none && step(Open) == none)
    }
    // The approaches of the ring finger in the recordings that were no ring pinch.
    for (other in listOf(.032f to .0125f, .0244f to .0252f, .0184f to .0201f, .0057f to .0112f)) Hand().run {
        step(Open)
        step(ring(at = .024f, index = other.first, middle = other.second), fingers = ringOnly)
        check(gestures.hold == null)
        // The fist opens, and the ring finger leaves the thumb last.
        check(step(ring(at = .024f), fingers = ringOnly) == none && gestures.hold == null)
        step(Open)
        check(step(ring(), fingers = ringOnly) == started)
    }
    // A ring finger that comes along does not disturb a pan or a zoom.
    Hand().run {
        step(Open)
        check(step(ring(at = .024f, index = .005f, middle = .03f)) == started && gestures.hold!!.finger == ViewFinger.INDEX)
        check(step(ring(at = .024f, index = .005f, middle = .03f)) == none && gestures.hold != null)
    }
    val both = PinchThresholds.Default
    check(both.ringClosed("LEFT", .0275f) && !both.ringClosed("LEFT", .031f))
    check(both.ringClosed("RIGHT", .02f) && !both.ringClosed("RIGHT", .0285f))
    check(!both.ringClosed("LEFT", FingerPinch(.09f, .09f).ringMetres)) { "an untracked ring finger pinches" }
    val file = WorkspaceFile(handMouse = true)
    check(file.viewFingers == ringOnly && file.copy(handMouse = false).viewFingers == AllFingers)
    check(file.copy(viewGestures = ViewGestureSettings(ringPinch = false)).viewFingers.isEmpty())
    check(file.copy(handsOff = true).viewFingers.isEmpty() && file.copy(layoutMode = true).viewFingers.isEmpty())
}

private fun ray(degrees: Float): FloatArray {
    val angle = Math.toRadians(degrees.toDouble())
    return floatArrayOf(kotlin.math.sin(angle).toFloat(), 0f, -kotlin.math.cos(angle).toFloat())
}

private fun checkGaze() {
    val settings = ViewGestureSettings()
    val eye = FloatArray(3)
    fun look(degrees: Float) = GazeView(listOf(eye to ray(degrees)), eye, ray(0f), .6f)
    val aim = mapOf("RIGHT" to ray(0f))
    fun allowed(degrees: Float) =
        GazeCheck().run {
            update(0, aim, look(degrees), settings)
            allows("RIGHT", 0, true)
        }
    check(allowed(0f) && allowed(20f) && allowed(-24f) && !allowed(30f) && !allowed(90f))
    val check = GazeCheck()
    check.update(0, aim, look(0f), settings)
    check.update(200, aim, look(60f), settings)
    check(check.allows("RIGHT", 200, true)) { "a glance just before the pinch counts" }
    check.update(400, aim, look(60f), settings)
    check(!check.allows("RIGHT", 400, true))
    check(kotlin.math.abs(check.degrees("RIGHT")!! - 60f) < .1f)
    check(check.allows("RIGHT", 400, false))
    check(check.allows("LEFT", 400, true)) { "an unmeasured contact is allowed" }
    // One good eye is enough. Without eyes the whole view counts, but nothing beyond it.
    val oneEye = GazeView(listOf(eye to ray(70f), eye to ray(5f)), eye, ray(0f), .6f)
    check(GazeCheck().run { update(0, aim, oneEye, settings);allows("RIGHT", 0, true) })
    fun blind(degrees: Float) =
        GazeCheck().run {
            update(0, aim, GazeView(emptyList(), eye, ray(degrees), .6f), settings)
            allows("RIGHT", 0, true)
        }
    check(blind(33f) && !blind(50f))
    val odd = ViewGestureSettings(true, Float.NaN, 99f, false, 0f, false).bounded()
    check(odd == ViewGestureSettings(panSpeed = 3f, zoomSpeed = .25f))
    // Each settings page resets only what it shows.
    val changed = ViewGestureSettings(false, 40f, 2f, true, .5f, true, true, false, false, false, gazeCheckFist = false)
    check(changed.withDefaultMovement().withDefaultGazeCheck() == ViewGestureSettings())
    check(changed.withDefaultMovement() == ViewGestureSettings(false, 40f, gazeCheckPalm = false, gazeCheckAim = false, gazeCheckFist = false))
    check(changed.withDefaultGazeCheck() == ViewGestureSettings(true, 25f, 2f, true, .5f, true, true, ringPinch = false))
}

private fun placement(pose: Pose, width: Float = 1.6f, u: Float = .5f, v: Float = .5f) =
    MonitorPlacement("id", "id", pose, width, width * .6f, 0f, 2560, 1536, 60, viewCenterU = u, viewCenterV = v)

/** The curve of a desktop, with its map centered on an image point other than its center if given. */
private fun meshOf(
    desktop: MonitorPlacement,
    eye: FloatArray,
    focus: FloatArray = desktop.flatCenter(),
): MonitorMesh {
    val local = viewerInMonitor(eye, desktop.pose.position, desktop.pose.rotation)
    return desktopSphericalMesh(
        desktop.physicalWidthM, desktop.physicalHeightM, local, desktop.flatCenter(), 0f, focus[0], focus[1],
    )
}

/** Where an image point is in desk space, on a [mesh] at a pose of its own or on a flat desktop. */
private fun pixel(
    desktop: MonitorPlacement,
    mesh: MonitorMesh?,
    u: Float,
    v: Float,
    pose: Pose = desktop.pose,
): FloatArray {
    val flat = monitorProjectionCenter(desktop.physicalWidthM, desktop.physicalHeightM, u, v)
    return transformPoint(pose, mesh?.project(flat) ?: flat)
}

private fun grip(
    desktop: MonitorPlacement,
    eye: FloatArray,
    curved: Boolean,
    u: Float,
    v: Float,
    authored: MonitorPlacement = desktop,
): ViewGrip {
    val mesh = if (curved) meshOf(desktop, eye) else null
    return ViewGrip(desktop, authored, eye, pixel(desktop, mesh, u, v), mesh)
}

private fun degrees(a: FloatArray, b: FloatArray) =
    Math.toDegrees(
        kotlin.math.acos(wideDot(normalize3(a), normalize3(b)).coerceIn(-1f, 1f)).toDouble()
    )

/** The direction in which the image runs to its right, at the middle of the view. */
private fun rightward(desktop: MonitorPlacement, mesh: MonitorMesh?, pose: Pose = desktop.pose): FloatArray {
    fun beside(step: Float) = pixel(desktop, mesh, desktop.viewCenterU + step, desktop.viewCenterV, pose)
    return subtract(beside(.02f), beside(-.02f))
}

private fun tilted(): FloatArray {
    val half = Math.toRadians(20.0) / 2
    // A layout that leans back and is rolled a little, as for a wearer who lies down.
    return multiplyQuaternion(
        floatArrayOf(kotlin.math.sin(half).toFloat(), 0f, 0f, kotlin.math.cos(half).toFloat()),
        floatArrayOf(0f, 0f, .1f, kotlin.math.sqrt(.99f)),
    )
}

private fun checkFraming(curved: Boolean, level: FloatArray) {
    val eye = floatArrayOf(.1f, .2f, .3f)
    val home = Pose(add(eye, rotateVector(level, 0f, 0f, -1.2f)), level)
    val authored = placement(home)
    fun mesh(desktop: MonitorPlacement) = if (curved) meshOf(desktop, eye) else null
    val upright = rightward(authored, mesh(authored))
    val held = grip(authored, eye, curved, .3f, .4f)
    val sight = subtract(held.contact, eye)
    val hand = add(eye, rotateVector(level, .1f, -.2f, -.4f))
    /** The desktop after the hand has moved this far to the right and up as seen from the eye. */
    fun ViewGrip.dragged(x: Float, y: Float, speed: Float = 1f): MonitorPlacement {
        val across = quaternionBetween(rotateVector(level, 0f, 0f, -1f), subtract(contact, eye))
        val side = rotateVector(level, x, y, 0f)
        return panned(hand, add(hand, rotateVector(across, side[0], side[1], side[2])), speed, 1f)
    }

    /** What Focus promises: the home orientation, and the middle of the view in its place. */
    fun checkFramed(desktop: MonitorPlacement) {
        check(desktop.freePose && desktop.pose.rotation.contentEquals(level)) { "the desktop turned" }
        val middle = pixel(desktop, mesh(desktop), desktop.viewCenterU, desktop.viewCenterV)
        check(distance(middle, home.position) < 1e-4f) { "the middle of the view moved" }
        if (desktop.viewCenterU in .05f..(.95f))
            check(degrees(rightward(desktop, mesh(desktop)), upright) < .2) { "the image tilted" }
    }

    // The held point stays where it is, and at normal speed it moves twice as far as the hand.
    check(distance(held.dragged(0f, 0f).pose.position, home.position) < 1e-3f) { "a pan starts with a jump" }
    val reach = distance(eye, hand)
    for ((x, y) in listOf(.03f to 0f, 0f to -.02f, -.04f to .03f)) {
        val moved = held.dragged(x, y)
        checkFramed(moved)
        check(moved.physicalWidthM == authored.physicalWidthM)
        val now = subtract(pixel(moved, mesh(moved), .3f, .4f), eye)
        val seen = Math.toDegrees(2.0 * kotlin.math.hypot(x, y) / reach)
        check(kotlin.math.abs(degrees(now, sight) - seen) < .12 * seen) { "the held point left the hand" }
        val still = FloatArray(3) { sight[it] / wideLength(sight) }
        val shift = subtract(normalize3(now), still)
        check(degrees(shift, rotateVector(level, x, y, 0f)) < 25.0) { "it went another way" }
    }
    fun slid(moved: MonitorPlacement) = moved.viewCenterU - authored.viewCenterU
    check(kotlin.math.abs(slid(held.dragged(.02f, 0f, 2f)) - 2f * slid(held.dragged(.02f, 0f))) < 1e-4f)
    check(kotlin.math.abs(slid(held.dragged(.02f, 0f, -1f)) + slid(held.dragged(.02f, 0f))) < 1e-4f)

    // A window that Focus has framed is the same kind of placement, so a pan goes on from there.
    val focused =
        focusDesktopRegion(
            authored, floatArrayOf(.6f, .1f, .9f, .5f), Pose(eye, level), .6f, .5f, 1f, curved, home,
        )
    checkFramed(focused)
    val onward = grip(focused, eye, curved, .7f, .3f, authored)
    check(distance(onward.dragged(0f, 0f).pose.position, focused.pose.position) < 1e-2f)
    checkFramed(onward.dragged(.05f, .02f))

    // Separate pans back and forth return to the start, at every corner.
    var walked = authored
    for (sign in listOf(1f, -1f)) for ((x, y) in listOf(.03f to 0f, 0f to .02f)) {
        val next = grip(walked, eye, curved, walked.viewCenterU, walked.viewCenterV, authored)
        walked = next.dragged(x * sign, y * sign)
        checkFramed(walked)
    }
    check(distance(walked.pose.position, home.position) < 1e-3f)

    // However far the hand goes, the middle of the view stays on the image.
    val far = held.dragged(3f, 0f)
    check(far.viewCenterU == 0f)
    checkFramed(far)

    // One drag crosses an enlarged desktop from edge to edge, and its end is as fast as its start.
    for (factor in listOf(2f, 8f)) {
        val large = held.zoomed(factor)
        val start = large.copy(viewCenterU = 1f).let {
            val center = it.flatCenter()
            it.copy(pose = Pose(subtract(home.position, rotateVector(level, center[0], center[1], 0f)), level))
        }
        val edge = grip(start, eye, curved, 1f, start.viewCenterV, authored)
        val travel = large.physicalWidthM / 1.2f * reach / 2f
        fun at(share: Float) = edge.dragged(travel * share, 0f).viewCenterU
        for (share in listOf(.25f, .5f, .75f, 1f))
            check(kotlin.math.abs(at(share) - (1f - share)) < .01f) { "the pan stalled at $share of ${factor}x" }
        checkFramed(edge.dragged(travel * .5f, 0f))
    }

    for (factor in listOf(1.3f, 2f, 3f)) {
        val preview = held.zoomPreview(factor)
        check(distance(held.heldIn(preview), held.contact) < 1e-4f) { "the beam moved during a zoom" }
        val contact = subtract(held.contact, preview.pose.position)
        val original = subtract(held.contact, authored.pose.position)
        for (axis in 0..2) check(kotlin.math.abs(contact[axis] - original[axis] * factor) < 1e-4f)
        val zoomed = held.zoomed(factor)
        checkFramed(zoomed)
        check(kotlin.math.abs(zoomed.physicalWidthM - 1.6f * factor) < 1e-4f)
        val now = pixel(zoomed, mesh(zoomed), .3f, .4f)
        check(degrees(subtract(now, eye), sight) < .3) { "the zoom left the held point" }
        // Zooming back out at the same point ends at the size and place of the start.
        val back = grip(zoomed, eye, curved, .3f, .4f, authored)
        check(kotlin.math.abs(back.boundedZoom(.01f) * factor - 1f) < 1e-4f)
        val returned = back.zoomed(back.boundedZoom(.01f))
        check(distance(returned.pose.position, authored.pose.position) < .02f)
    }
    // One hand pans and zooms at once. Along the line of sight it only zooms, across it only pans.
    val pull = rotateVector(level, 0f, 0f, 0f).indices.map { -sight[it] / wideLength(sight) * .1f }.toFloatArray()
    check(kotlin.math.abs(held.pulledCloser(hand, add(hand, pull), 1f) - .1f) < 1e-5f)
    val sideways = quaternionBetween(rotateVector(level, 0f, 0f, -1f), sight).let {
        val side = rotateVector(level, .03f, -.02f, 0f)
        rotateVector(it, side[0], side[1], side[2])
    }
    check(kotlin.math.abs(held.pulledCloser(hand, add(hand, sideways), 1f)) < 1e-5f)
    val pulledOnly = held.pannedAndZoomed(hand, add(hand, pull), 1f, 1f, 2f)
    check(distance(pulledOnly.pose.position, held.zoomed(2f).pose.position) < 1e-4f) { "a pull moved the image" }
    for (factor in listOf(1f, 1.5f, 3f)) {
        val next = held.pannedAndZoomed(hand, add(hand, sideways), 1f, 1f, factor)
        checkFramed(next)
        check(kotlin.math.abs(held.growth(next) - factor) < 1e-5f)
        val panned = held.dragged(.03f, -.02f)
        val apart = degrees(
            subtract(pixel(next, mesh(next), .3f, .4f), eye), subtract(pixel(panned, mesh(panned), .3f, .4f), eye),
        )
        check(apart < .5) { "the zoom took the held point $apart degrees off the hand" }
        // The preview shows what the release makes: all of it when flat, and its middle on a curve.
        val preview = held.previewOf(next)!!
        fun shown(u: Float, v: Float): FloatArray {
            val flat = monitorProjectionCenter(authored.physicalWidthM, authored.physicalHeightM, u, v)
            val local = held.mesh?.project(flat) ?: flat
            return transformPoint(preview.pose, FloatArray(3) { local[it] * preview.scale })
        }
        check(distance(shown(next.viewCenterU, next.viewCenterV), home.position) < 6e-3f)
        check(distance(held.heldIn(preview), shown(.3f, .4f)) < 1e-4f) { "the beam left the held point" }
        if (!curved) for ((u, v) in listOf(.1f to .2f, .9f to .7f))
            check(distance(shown(u, v), pixel(next, null, u, v)) < 1e-4f)
    }
    // A curve cannot slide all the way across an enlarged desktop. A flat surface can.
    val wide = grip(held.zoomed(3f), eye, curved, .3f, .4f, authored)
    val across = add(hand, rotateVector(level, -1.5f, 0f, 0f))
    check((wide.previewOf(wide.pannedAndZoomed(hand, across, 1f, 1f, 1.1f)) == null) == curved)

    check(held.boundedZoom(.5f) == 1f && held.boundedZoom(100f) == 8f)
    check(held.boundedZoom(Float.NaN) == 1f)
}

/** During a pan the old curve stands in for the new one. */
private fun checkFit(level: FloatArray) {
    val eye = floatArrayOf(.1f, .2f, .3f)
    val home = Pose(add(eye, rotateVector(level, 0f, 0f, -1.2f)), level)
    val large = placement(home, width = 4f)
    fun slide(u: Float, v: Float): MonitorPlacement {
        val next = large.copy(viewCenterU = u, viewCenterV = v)
        val center = next.flatCenter()
        return next.copy(pose = Pose(subtract(home.position, rotateVector(level, center[0], center[1], 0f)), level))
    }
    val upright = rightward(large, meshOf(large, eye))
    // The gaze may have centered the map anywhere.
    for (focus in listOf(floatArrayOf(0f, 0f), floatArrayOf(.7f, -.4f))) {
        val old = meshOf(large, eye, focus)
        check(old.fitTo(large).let { it.position === home.position && it.rotation === level })
        check(old.standsInFor(slide(.6f, .5f)) && !old.standsInFor(slide(.05f, .5f)))
        check(!old.standsInFor(large.copy(physicalWidthM = 5f))) { "a curve of another size" }
        // Where the curve already is counts, however far the wearer looks to the side.
        check(meshOf(large, eye, floatArrayOf(1.9f, 0f)).run { standsInFor(large) && !standsInFor(slide(.4f, .5f)) })
        for ((u, v) in listOf(.51f to .49f, .6f to .6f, .3f to .8f, .85f to .15f)) {
            val next = slide(u, v)
            val fit = old.fitTo(next).let { Pose(it.position, it.rotation) }
            check(distance(pixel(next, old, u, v, fit), home.position) < 5e-3f) { "the stand-in is beside" }
            // Far from the map's center the image is squeezed. That bends its axes, but evenly, so
            // the rotation is what is left between the two.
            fun apart(du: Float, dv: Float) =
                subtract(pixel(next, old, u + du, v + dv, fit), pixel(next, old, u - du, v - dv, fit))
            val right = apart(.01f, 0f)
            val up = apart(0f, -.01f * large.physicalWidthM / large.physicalHeightM)
            val x = normalize3(upright)
            val y = rotateVector(level, 0f, 1f, 0f)
            val turn =
                kotlin.math.atan2(
                    wideDot(right, y) - wideDot(up, x),
                    wideDot(right, x) + wideDot(up, y),
                )
            check(kotlin.math.abs(turn) < .02f) { "the stand-in is tilted by $turn" }
            check(kotlin.math.abs(distance(transformPoint(fit, old.eye), eye)) < 5e-3f) { "it left the eye" }
        }
        // After a small slide a new curve looks the same.
        val next = slide(.514f, .5f)
        val fit = old.fitTo(next).let { Pose(it.position, it.rotation) }
        val new = meshOf(next, eye, floatArrayOf(focus[0], focus[1]))
        for ((u, v) in listOf(.4f to .4f, .6f to .6f, .5f to .3f)) {
            val apart = degrees(subtract(pixel(next, old, u, v, fit), eye), subtract(pixel(next, new, u, v), eye))
            check(apart < 1.0) { "the hand-over is visible: $apart" }
        }
    }
}

/** A fist starts Follow after 200 ms, whatever came before, and survives doubtful frames. */
private fun checkFist() {
    val firm = mapOf("RIGHT" to FistShape.FIRM)
    val loose = mapOf("RIGHT" to FistShape.LOOSE)
    val open = mapOf("RIGHT" to FistShape.OPEN)
    fun FistGesture.run(times: LongProgression, shapes: Map<String, FistShape>, allowed: Boolean = true): Boolean {
        var held = false
        for (at in times) held = update(at, shapes) { allowed }
        return held
    }
    FistGesture().run {
        // The first thing that is seen of the hand is a fist, as after a wake.
        check(!run(0L..190L step 10, firm) && run(200L..200L, firm) && side == "RIGHT")
        check(run(210L..400L step 10, loose)) // Fingers that give way a little.
        check(run(410L..800L step 10, emptyMap())) // The hand moves too fast to be read.
        check(run(810L..1000L step 10, firm) && run(1010L..1050L step 10, open)) // Misread frames.
        check(run(1060L..1100L step 10, firm))
        check(!run(1110L..1160L step 10, open) && side == null)
        check(!run(1170L..1400L step 10, loose)) // A relaxed hand starts nothing.
    }
    FistGesture().run {
        check(run(0L..300L step 10, firm))
        check(!run(310L..720L step 10, emptyMap())) // The hand is gone.
        check(!run(730L..920L step 10, firm) && run(930L..930L, firm)) // It counts anew.
    }
    FistGesture().run {
        run(0L..300L step 10, firm)
        spend()
        check(!run(310L..900L step 10, firm) && spent) // The same fist after a reset.
        check(!run(910L..960L step 10, open) && !spent)
        check(run(970L..1170L step 10, firm)) // Half a second later without a wide open hand.
    }
    FistGesture().run {
        check(!run(0L..500L step 10, firm, allowed = false) && refused == "RIGHT")
        check(run(510L..510L, firm) && refused == null) // A glance at it is enough.
        check(run(520L..900L step 10, firm, allowed = false)) // The check never ends it.
    }
    FistGesture().run {
        run(0L..100L step 10, firm)
        spend()
        val both = firm + ("LEFT" to FistShape.FIRM)
        check(!run(110L..300L step 10, both) && run(310L..310L, both) && side == "LEFT")
    }
    val wrist = floatArrayOf(0f, 0f, 0f)
    val palm = floatArrayOf(0f, .05f, 0f)
    fun shape(y: Float, z: Float) = fistShape(wrist, palm, List(4) { floatArrayOf(0f, y, z) }, .09f)
    check(shape(.06f, .03f) == FistShape.FIRM && shape(.07f, .065f) == FistShape.LOOSE)
    check(shape(.1f, .06f) == FistShape.OPEN)
}

fun main() {
    checkFist()
    checkRecognizer()
    checkIndexZoom(); checkRing()
    checkGaze()
    for (level in listOf(floatArrayOf(0f, 0f, 0f, 1f), tilted())) for (curved in
        listOf(false, true)) checkFraming(curved, level)
    checkFit(floatArrayOf(0f, 0f, 0f, 1f))
    checkFit(tilted())
    check(kotlin.math.abs(zoomFactor(.1f, 1f, false) - 2f) < 1e-5f) { "pulling enlarges" }
    check(kotlin.math.abs(zoomFactor(-.1f, 1f, false) - .5f) < 1e-5f)
    check(kotlin.math.abs(zoomFactor(-.05f, 2f, true) - 2f) < 1e-5f)
    println("Passed: pan, zoom and restore pinches, an index pinch that does both, refusal and release, lenient gaze check, upright pans like Focus, the curve that stands in during a pan, zoom around the held point, bounds")
}
"""
)
run_check("ViewGesturesCheck", code)
