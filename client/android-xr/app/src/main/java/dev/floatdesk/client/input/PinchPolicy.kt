package dev.floatdesk.client.input

/**
 * How far the index and the middle finger must stay from the thumb when a ring pinch starts, in
 * meters. Fists, relaxed hands and middle pinches bring the ring finger to the thumb as well. In
 * the recordings one of the other two was then within 35 mm. In ring pinches they stayed at least
 * 55 mm away.
 */
private const val RingOthersApartM = .045f

/**
 * User settings shared by mouse, focus selection, the view gestures and two-hand acquisition. Never
 * adapt while using them.
 *
 * A ring pinch closes less tightly than the others, and its distances are larger. That is safe only
 * together with [ringAlone].
 */
internal data class PinchThresholds(
    val leftIndexMm: Float = 15.5f,
    val rightIndexMm: Float = 12.5f,
    val leftMiddleMm: Float = 15f,
    val rightMiddleMm: Float = 14f,
    val leftRingMm: Float = 30f,
    val rightRingMm: Float = 26f,
) {
    fun indexMetres(side: String) = (if (side == "LEFT") leftIndexMm else rightIndexMm) / 1000f

    fun middleMetres(side: String) = (if (side == "LEFT") leftMiddleMm else rightMiddleMm) / 1000f

    fun ringMetres(side: String) = (if (side == "LEFT") leftRingMm else rightRingMm) / 1000f

    fun indexClosed(side: String, separation: Float) =
        separation.isFinite() && separation >= 0f && separation <= indexMetres(side)

    fun middleClosed(side: String, separation: Float) =
        separation.isFinite() && separation >= 0f && separation <= middleMetres(side)

    fun ringClosed(side: String, separation: Float) =
        separation.isFinite() && separation >= 0f && separation <= ringMetres(side)

    /** Whether the other fingers are far enough from the thumb for a ring pinch to start. */
    fun ringAlone(indexSeparation: Float, middleSeparation: Float) =
        indexSeparation >= RingOthersApartM && middleSeparation >= RingOthersApartM

    fun valid() =
        listOf(leftIndexMm, rightIndexMm, leftMiddleMm, rightMiddleMm, leftRingMm, rightRingMm)
            .all { it.isFinite() && it > 0f }

    companion object {
        val Default = PinchThresholds()
    }
}
