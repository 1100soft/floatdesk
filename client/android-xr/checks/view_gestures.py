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
        "VectorMath.kt",
        "ViewProjection.kt",
        "ViewerGeometry.kt",
        "PoseMath.kt",
        "PointerControl.kt",
        "PinchPolicy.kt",
        "MouseGestures.kt",
        "ViewGestureSettings.kt",
        "ViewGestures.kt",
        "GazeCheck.kt",
        "WorkspaceModel.kt",
        "DeskLayout.kt",
        "ViewLayers.kt",
        "WorkspacePlacement.kt",
        "OriginTransforms.kt",
        "LayoutRecords.kt",
        "VideoGeometry.kt",
        "ViewFraming.kt",
    )
    + lateral_hand_delta
    + """
private val Open = FingerPinch(.07f, .07f, FloatArray(3))

private fun index(x: Float = 0f) = FingerPinch(.005f, .07f, floatArrayOf(x, 0f, 0f))

private fun middle(x: Float = 0f) = FingerPinch(.07f, .005f, floatArrayOf(x, 0f, 0f))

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
    ): ViewGestureEvent {
        now += after
        val samples = buildMap {
            sample?.let { put("RIGHT", it) }
            other?.let { put("LEFT", it) }
        }
        return gestures.update(now, enabled, samples) {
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
        check(step(Open, 200) == ViewGestureEvent.TAPPED_ZOOM)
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
            allows("RIGHT", 0, settings)
        }
    check(allowed(0f) && allowed(20f) && allowed(-24f) && !allowed(30f) && !allowed(90f))
    val check = GazeCheck()
    check.update(0, aim, look(0f), settings)
    check.update(200, aim, look(60f), settings)
    check(check.allows("RIGHT", 200, settings)) { "a glance just before the pinch counts" }
    check.update(400, aim, look(60f), settings)
    check(!check.allows("RIGHT", 400, settings))
    check(kotlin.math.abs(check.degrees("RIGHT")!! - 60f) < .1f)
    check(check.allows("RIGHT", 400, settings.copy(gazeCheck = false)))
    check(check.allows("LEFT", 400, settings)) { "an unmeasured contact is allowed" }
    // One good eye is enough. Without eyes the whole view counts, but nothing beyond it.
    val oneEye = GazeView(listOf(eye to ray(70f), eye to ray(5f)), eye, ray(0f), .6f)
    check(GazeCheck().run { update(0, aim, oneEye, settings);allows("RIGHT", 0, settings) })
    fun blind(degrees: Float) =
        GazeCheck().run {
            update(0, aim, GazeView(emptyList(), eye, ray(degrees), .6f), settings)
            allows("RIGHT", 0, settings)
        }
    check(blind(33f) && !blind(50f))
    val odd = ViewGestureSettings(true, Float.NaN, 99f, false, 0f, false).bounded()
    check(odd == ViewGestureSettings(panSpeed = 3f, zoomTravelM = .05f))
}

private fun placement(pose: Pose, width: Float = 1.6f, u: Float = .5f, v: Float = .5f) =
    MonitorPlacement("id", "id", pose, width, width * .6f, 0f, 2560, 1536, 60, viewCenterU = u, viewCenterV = v)

private fun meshOf(desktop: MonitorPlacement, eye: FloatArray): MonitorMesh {
    val center =
        monitorProjectionCenter(
            desktop.physicalWidthM,
            desktop.physicalHeightM,
            desktop.viewCenterU,
            desktop.viewCenterV,
        )
    val local = viewerInMonitor(eye, desktop.pose.position, desktop.pose.rotation)
    return desktopSphericalMesh(
        desktop.physicalWidthM, desktop.physicalHeightM, local, center, 0f, center[0], center[1],
    )
}

/** Where the image point is in desk space. */
private fun pixel(desktop: MonitorPlacement, eye: FloatArray, curved: Boolean, u: Float, v: Float): FloatArray {
    val flat = monitorProjectionCenter(desktop.physicalWidthM, desktop.physicalHeightM, u, v)
    val local = if (curved) meshOf(desktop, eye).project(flat, onTriangles = true) else flat
    return transformPoint(desktop.pose, local)
}

private fun grip(
    desktop: MonitorPlacement,
    eye: FloatArray,
    curved: Boolean,
    u: Float,
    v: Float,
    authored: MonitorPlacement = desktop,
) =
    ViewGrip(
        desktop, authored, authored.pose, eye, pixel(desktop, eye, curved, u, v), u, v,
        if (curved) meshOf(desktop, eye) else null,
    )

private fun degrees(a: FloatArray, b: FloatArray) =
    Math.toDegrees(
        kotlin.math.acos(wideDot(normalize3(a), normalize3(b)).coerceIn(-1f, 1f)).toDouble()
    )

/** Tilt of the desktop's horizontal axis out of the horizontal plane of [level]. */
private fun roll(desktop: MonitorPlacement, level: FloatArray): Float {
    val right = rotateVector(desktop.pose.rotation, 1f, 0f, 0f)
    return wideDot(right, rotateVector(level, 0f, 1f, 0f))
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
    val forward = rotateVector(level, 0f, 0f, -1.2f)
    val authored = placement(Pose(add(eye, forward), level))
    val held = grip(authored, eye, curved, .3f, .4f)
    val sight = subtract(held.contact, eye)
    val hand = add(eye, rotateVector(level, .1f, -.2f, -.4f))
    fun toward(x: Float, y: Float, speed: Float = 1f) =
        held.draggedDirection(hand, add(hand, rotateVector(level, x, y, 0f)), speed, 1f)

    // The held point stays where it is, and follows the hand at the angle at which the eye sees it.
    check(degrees(toward(0f, 0f), sight) < .1)
    val reach = distance(eye, hand)
    val seen = Math.toDegrees(kotlin.math.atan2(.05, reach.toDouble()))
    check(kotlin.math.abs(degrees(toward(0f, .05f), sight) - seen) < 1.5)
    check(degrees(toward(.05f, 0f, 2f), sight) > 1.7 * degrees(toward(.05f, 0f), sight))
    check(wideDot(subtract(toward(.05f, 0f), normalize3(sight)),
        subtract(toward(.05f, 0f, -1f), normalize3(sight))) < 0f) { "a reversed pan goes the other way" }

    for ((x, y) in listOf(.05f to 0f, 0f to -.05f, -.08f to .06f)) {
        val direction = toward(x, y)
        val moved = held.panned(direction)!!
        check(moved.freePose && moved.physicalWidthM == authored.physicalWidthM)
        val now = pixel(moved, eye, curved, .3f, .4f)
        check(degrees(subtract(now, eye), direction) < .2) { "the held point left the hand" }
        if (curved) {
            check(kotlin.math.abs(distance(moved.pose.position, eye) - 1.2f) < 1e-3f)
            val before = viewerInMonitor(eye, authored.pose.position, authored.pose.rotation)
            val after = viewerInMonitor(eye, moved.pose.position, moved.pose.rotation)
            check(distance(before, after) < 1e-3f) { "a pan must not need another mesh" }
            check(kotlin.math.abs(roll(moved, level)) < 1e-4f) { "a pan rolled the desktop" }
        } else check(moved.pose.rotation.contentEquals(level))
    }

    // A round trip of separate pans returns to the start without roll or drift.
    var walked = authored
    val steps = listOf(.06f to 0f, 0f to .06f, -.06f to 0f, 0f to -.06f)
    repeat(5) {
        for ((x, y) in steps) {
            val next = grip(walked, eye, curved, .5f, .5f, authored)
            val aim = next.draggedDirection(hand, add(hand, rotateVector(level, x, y, 0f)), 1f, 1f)
            walked = next.panned(aim)!!
        }
    }
    if (curved) check(kotlin.math.abs(roll(walked, level)) < 1e-3f)
    check(distance(walked.pose.position, authored.pose.position) < .15f)

    // However far the hand goes, the desktop still covers its home.
    val far = held.panned(normalize3(add(normalize3(sight), rotateVector(level, 1.5f, 0f, 0f))))!!
    val edge = pixel(far, eye, curved, 0f, .5f)
    check(degrees(subtract(edge, eye), forward) < 1.5) { "the desktop left its home" }

    for (factor in listOf(1.3f, 2f, 3f)) {
        val preview = held.zoomPreview(factor)
        val contact = subtract(held.contact, preview.pose.position)
        val original = subtract(held.contact, authored.pose.position)
        for (axis in 0..2) check(kotlin.math.abs(contact[axis] - original[axis] * factor) < 1e-4f)
        val zoomed = held.zoomed(factor, eye, 0f)
        check(kotlin.math.abs(zoomed.physicalWidthM - 1.6f * factor) < 1e-4f && zoomed.freePose)
        val now = pixel(zoomed, eye, curved, .3f, .4f)
        check(degrees(subtract(now, eye), sight) < .3) { "the zoom left the held point" }
        if (curved) {
            check(kotlin.math.abs(roll(zoomed, level)) < 1e-4f)
            check(kotlin.math.abs(distance(now, eye) - distance(held.contact, eye)) < .02f)
        }
        // Zooming back out at the same point ends at the size and place of the start.
        val back = grip(zoomed, eye, curved, .3f, .4f, authored)
        check(kotlin.math.abs(back.boundedZoom(.01f) * factor - 1f) < 1e-4f)
        val returned = back.zoomed(back.boundedZoom(.01f), eye, 0f)
        check(distance(returned.pose.position, authored.pose.position) < .02f)
    }
    check(held.boundedZoom(.5f) == 1f && held.boundedZoom(100f) == 8f)
    check(held.boundedZoom(Float.NaN) == 1f)
}

fun main() {
    checkRecognizer()
    checkGaze()
    for (level in listOf(floatArrayOf(0f, 0f, 0f, 1f), tilted())) for (curved in
        listOf(false, true)) checkFraming(curved, level)
    check(kotlin.math.abs(zoomFactor(.15f, .15f, false) - 2f) < 1e-5f)
    check(kotlin.math.abs(zoomFactor(-.15f, .15f, false) - .5f) < 1e-5f)
    check(kotlin.math.abs(zoomFactor(.15f, .15f, true) - .5f) < 1e-5f)
    println("Passed: pan, zoom and restore pinches, refusal and release, lenient gaze check, level pans on a fixed mesh, zoom around the held point, bounds")
}
"""
)
run_check("ViewGesturesCheck", code)
