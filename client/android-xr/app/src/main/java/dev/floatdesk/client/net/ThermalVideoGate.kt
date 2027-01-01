// Deciding from the heat of the headset how much video it gets.
package dev.floatdesk.client.net

/** What the heat of the headset allows. */
internal enum class HeatStep {
    Full,
    /** Fewer new pictures for the desktop and the windows, each as sharp as before. */
    Eased,
    /** No video at all. */
    Paused,
}

/**
 * Chooses the [HeatStep] from Android's thermal level and, where there is one, the temperature of
 * the [HeatSensor].
 *
 * The video pauses at the critical level and comes back after the level has been moderate or cooler
 * for [recoveryMs]. The step before that needs the temperature, because Android's level is the same
 * from ordinary use up to the pause. Video that comes back after a pause is eased as well, since at
 * the full rate the headset was critical again within two minutes.
 */
internal class ThermalVideoGate(
    private val recoveryMs: Long = 2_000,
    /** How long the temperature stays below [FullBelowC] before the full rate returns. */
    private val easedMs: Long = 30_000,
    /** How long the video is eased after a pause if the temperature is unknown. */
    private val easedBlindMs: Long = 300_000,
) {
    private var step = HeatStep.Full
    private var coolSince: Long? = null

    /** [level] is one of `PowerManager.THERMAL_STATUS_…` and [now] is in milliseconds. */
    fun update(level: Int, celsius: Float?, now: Long): HeatStep {
        val next =
            when {
                level >= CriticalLevel -> HeatStep.Paused
                step == HeatStep.Paused ->
                    if (cooled(level in 0..ModerateLevel, now, recoveryMs)) HeatStep.Eased else step
                step == HeatStep.Eased -> {
                    val wait = if (celsius == null) easedBlindMs else easedMs
                    if (cooled(celsius == null || celsius < FullBelowC, now, wait)) HeatStep.Full
                    else step
                }
                celsius != null && celsius >= EasedFromC -> HeatStep.Eased
                else -> HeatStep.Full
            }
        if (next != step || level >= CriticalLevel) coolSince = null
        step = next
        return next
    }

    /** Whether it has been [cool] in every call for [wait] milliseconds. */
    private fun cooled(cool: Boolean, now: Long, wait: Long): Boolean {
        if (!cool) {
            coolSince = null
            return false
        }
        val since = coolSince ?: now.also { coolSince = it }
        return now - since >= wait
    }

    companion object {
        private const val ModerateLevel = 2
        private const val CriticalLevel = 4

        /**
         * In degrees of the [HeatSensor], which shows 1.1 to 1.5 more than the sensor that makes
         * the level critical at 80. Ordinary use is at 74 to 78.5.
         */
        const val EasedFromC = 79.5f
        const val FullBelowC = 77.5f
    }
}
