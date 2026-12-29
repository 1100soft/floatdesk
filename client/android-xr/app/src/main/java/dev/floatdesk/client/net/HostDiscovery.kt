package dev.floatdesk.client.net

import java.net.InetSocketAddress

/**
 * Chooses the address at which the host is contacted, from the beacons that name it.
 *
 * It retries fresh interfaces advertised under the selected host's name, and never accepts an
 * unsolicited reply. The address [cable] of the same host is preferred: a working connection moves
 * there once the cable has proved steady, and leaves at once when it is withdrawn.
 */
internal class HostDiscovery(private val cable: InetSocketAddress? = null) {
    /** [since] is the start of an uninterrupted series of beacons. */
    private data class Candidate(val name: String, val since: Long, val seenAt: Long)

    private val candidates = linkedMapOf<InetSocketAddress, Candidate>()
    private var selected: InetSocketAddress? = null
    private var selectedName: String? = null
    private var selectedAt = 0L
    private var withdrawn: InetSocketAddress? = null
    /** Until then the cable is only used if nothing else answers. */
    private var cableBlockedUntil = 0L

    fun observe(address: InetSocketAddress, name: String, now: Long) {
        if (address == withdrawn) withdrawn = null
        val previous =
            candidates[address]?.takeIf { it.name == name && now - it.seenAt <= SteadyGapMs }
        candidates[address] = Candidate(name, previous?.since ?: now, now)
        candidates.entries.removeAll { now - it.value.seenAt > FreshMs }
        while (candidates.size > 32) candidates.remove(candidates.keys.first())
    }

    /** The way to this address is known to be gone, so do not wait for replies from it. */
    fun withdraw(address: InetSocketAddress) {
        candidates.remove(address)
        withdrawn = address
    }

    fun select(current: InetSocketAddress?, healthy: Boolean, now: Long): InetSocketAddress? {
        if (current == null) {
            val fresh = candidates.entries.filter { now - it.value.seenAt <= FreshMs }
            val first = fresh.firstOrNull { it.key == cable } ?: fresh.firstOrNull() ?: return null
            selectedName = first.value.name
            return choose(first.key, now)
        }
        if (selected != current) {
            selectedName = candidates[current]?.name
            return choose(current, now)
        }
        // A unicast reply may select the host before its first beacon arrives.
        if (selectedName == null) selectedName = candidates[current]?.name
        val name = selectedName ?: return current
        if (current != cable && cable != null && steadyCable(name, now)) return choose(cable, now)
        val gone = current == withdrawn
        if (!gone && (healthy || now - selectedAt < RetryMs)) return current
        val fresh =
            candidates
                .filter { it.value.name == name && now - it.value.seenAt <= FreshMs }
                .keys
                .toList()
        if (fresh.isEmpty()) return current
        val index = fresh.indexOf(current)
        val next = fresh[(index + 1) % fresh.size]
        if (next == current) return current
        // A cable that announces the host but does not reach it must not take the session back.
        if (current == cable && !gone) cableBlockedUntil = now + CableRetryMs
        return choose(next, now)
    }

    fun clear() {
        candidates.clear()
        selected = null
        selectedName = null
        selectedAt = 0
        withdrawn = null
        cableBlockedUntil = 0
    }

    private fun choose(address: InetSocketAddress, now: Long): InetSocketAddress {
        selected = address
        selectedAt = now
        return address
    }

    private fun steadyCable(name: String, now: Long): Boolean {
        val candidate = candidates[cable] ?: return false
        return candidate.name == name &&
            now >= cableBlockedUntil &&
            now - candidate.seenAt <= SteadyGapMs &&
            now - candidate.since >= SteadyMs
    }

    private companion object {
        /** How long after its last beacon an address may still be tried. */
        const val FreshMs = 10_000L
        /** Silence after which another address of the host is tried. */
        const val RetryMs = 2500L
        /** Beacons come every second. A longer gap than this starts a new series. */
        const val SteadyGapMs = 3000L
        const val SteadyMs = 1500L
        const val CableRetryMs = 30_000L
    }
}
