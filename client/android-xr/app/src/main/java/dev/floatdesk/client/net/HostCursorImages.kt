package dev.floatdesk.client.net

import android.os.Handler
import androidx.compose.runtime.MutableState
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Assembles the host's cursor from its fragments and shows the newest one per monitor in [shown].
 * Fragments arrive on the control thread, faster than main may run. At most one update waits there,
 * and it takes everything that has arrived until it runs.
 */
internal class HostCursorImages(
    private val main: Handler,
    private val shown: MutableState<Map<Int, CursorView>>,
) {
    private var assembler = CursorAssembler()
    private val pending = ConcurrentHashMap<Int, CursorView>()
    private val sequence = AtomicInteger()
    private val flushPosted = AtomicBoolean(false)

    fun push(fragment: CursorFragment) {
        val view = assembler.push(fragment)
        val previous = pending[fragment.monitor] ?: shown.value[fragment.monitor]
        // A move carries no pixels and keeps the shape that is known.
        val merged =
            if (view.pixels == null && previous?.pixels != null) {
                view.copy(pixels = previous.pixels)
            } else {
                view
            }
        pending[fragment.monitor] = merged
        sequence.incrementAndGet()
        if (flushPosted.compareAndSet(false, true)) {
            main.post { flush() }
        }
    }

    /** Forget what an earlier host sent. The caller clears [shown] on main. */
    fun clear() {
        pending.clear()
        assembler = CursorAssembler()
    }

    private fun flush() {
        val seen = sequence.get()
        shown.value = HashMap(pending)
        if (sequence.get() != seen) {
            main.post { flush() }
        } else {
            flushPosted.set(false)
            // A fragment may have come between the comparison and the reset.
            if (sequence.get() != seen && flushPosted.compareAndSet(false, true)) {
                main.post { flush() }
            }
        }
    }
}
