package dev.floatdesk.client.net

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Decides which control loop may still change the connection.
 *
 * A loop can outlive the connection it was started for, because it may be busy or waiting for a
 * packet when the wearer disconnects. Each loop therefore claims an epoch, and makes its changes in
 * a [step]. Once [revoke] has returned, no step of an earlier loop is running and none will start,
 * even if a new loop has been started in the meantime.
 *
 * The lock is taken before the monitor of `DeskConnection` and never while holding it.
 */
internal class ControlLoopOwnership {
    private val lock = ReentrantLock()
    private var epochs = 0
    /** The epoch of the owner, or 0 while there is none. */
    @Volatile private var owner = 0

    /** Take ownership for a new loop and return its epoch. */
    fun claim(): Int = lock.withLock {
        epochs++
        owner = epochs
        epochs
    }

    /**
     * End the ownership. Waits for a step that is running, but not for the loop. The owner is
     * cleared before waiting, so that a busy loop cannot keep taking the lock first.
     */
    fun revoke() {
        owner = 0
        lock.withLock {}
    }

    fun owns(epoch: Int) = owner == epoch

    /**
     * Run one change of the loop with this [epoch] and return its result, or null if the loop is no
     * longer the owner. Waiting for packets and sleeping do not belong in a step.
     */
    fun <T : Any> step(epoch: Int, change: () -> T): T? = lock.withLock {
        if (owns(epoch)) change() else null
    }
}
