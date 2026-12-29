#!/usr/bin/env python3
"""Check that an ended control loop changes nothing, and that video ports open all or none.

Uses local sockets on free ports and never starts a real connection, which would find the live host.
"""

from kotlin_harness import production, run_check


code = (
    "import java.net.*\nimport java.util.concurrent.*\nimport java.util.concurrent.atomic.*\n"
    + production("ControlLoopOwnership.kt", "VideoSockets.kt")
    + """
private fun CountDownLatch.arrives(what: String) = check(await(20, TimeUnit.SECONDS)) { "timed out: $what" }

/** A hello that is being handled when the wearer disconnects is finished first; a later one is refused. */
private fun checkLateHello() {
 val owner = ControlLoopOwnership()
 val epoch = owner.claim()
 val inside = CountDownLatch(1); val finish = CountDownLatch(1)
 val opened = AtomicInteger()
 val loop = Thread { owner.step(epoch) { inside.countDown(); finish.await(); opened.incrementAndGet() } }
 loop.start(); inside.arrives("the hello to be handled")
 val seen = AtomicInteger(-1)
 val main = Thread { owner.revoke(); seen.set(opened.get()) }
 main.start()
 while (main.state != Thread.State.WAITING && main.isAlive) Thread.sleep(1)
 check(main.isAlive && seen.get() == -1) { "disconnect did not wait for the hello that was being handled" }
 check(!owner.owns(epoch)) { "a busy loop could continue while disconnect waits" }
 finish.countDown(); main.join(20_000); loop.join(20_000)
 check(seen.get() == 1) { "disconnect continued before the hello was finished" }
 check(owner.step(epoch) { opened.incrementAndGet() } == null && opened.get() == 1) { "a late hello was handled" }
}

/** After quick restarts only the newest loop acts, also when the old loops are still running. */
private fun checkRestarts() {
 val owner = ControlLoopOwnership()
 val active = AtomicInteger(); val overlaps = AtomicInteger(); val stale = AtomicInteger()
 val current = AtomicInteger()
 val loops = List(40) {
  val epoch = owner.claim()
  current.set(epoch)
  val ran = CountDownLatch(1)
  val loop = Thread {
   while (true) {
    owner.step(epoch) {
     if (active.incrementAndGet() != 1) overlaps.incrementAndGet()
     if (current.get() != epoch) stale.incrementAndGet()
     active.decrementAndGet(); ran.countDown()
    } ?: break
   }
  }
  loop.start(); ran.arrives("a step of loop $epoch")
  owner.revoke()
  current.set(0) // From here on a step of this loop would be stale.
  loop
 }
 loops.forEach { it.join(20_000) }
 check(loops.none { it.isAlive }) { "an ended loop kept running" }
 check(overlaps.get() == 0 && stale.get() == 0) { "ended loops acted: overlaps=$overlaps stale=$stale" }
 val first = owner.claim(); val second = owner.claim()
 check(!owner.owns(first) && owner.owns(second)) { "two loops own the connection" }
 // A failing step must not keep the lock.
 check(runCatching { owner.step(second) { error("bad packet") } }.isFailure)
 val other = Thread { owner.step(second) { active.set(7) } }
 other.start(); other.join(20_000)
 check(active.get() == 7) { "a failing step kept the lock" }
}

private fun checkPorts() {
 val opened = mutableListOf<DatagramSocket>(); val ports = mutableListOf<Int>()
 fun open(failAt: Int): (Int) -> DatagramSocket = { port ->
  if (port == failAt) throw BindException("in use")
  ports += port
  DatagramSocket(0, InetAddress.getLoopbackAddress()).also { opened += it }
 }
 val all = VideoSockets.openAll(open(-1))
 check(ports == (48000..48005).toList() && all.none { it.isClosed }) { "ports $ports" }
 opened.clear()
 check(runCatching { VideoSockets.openAll(open(48003)) }.exceptionOrNull() is BindException)
 check(opened.size == 3 && opened.all { it.isClosed }) { "a failed start kept ports open" }

 // A stopped decoder closes its socket. The others must survive, also when reopening fails.
 all[1].close(); all[4].close(); opened.clear(); ports.clear()
 check(runCatching { VideoSockets.reopenClosed(all, open(48004)) }.exceptionOrNull() is BindException)
 check(ports == listOf(48001) && opened.single().isClosed) { "a failed reopen kept a port open" }
 check(listOf(0, 2, 3, 5).none { all[it].isClosed }) { "a failed reopen closed a port in use" }
 ports.clear()
 val again = VideoSockets.reopenClosed(all, open(-1))
 check(ports == listOf(48001, 48004) && again.none { it.isClosed })
 check(listOf(0, 2, 3, 5).all { again[it] === all[it] }) { "an open port was replaced" }
 again.forEach { it.close() }
}

fun main() {
 checkLateHello(); checkRestarts(); checkPorts()
 println("PASS control ownership: late hello, quick restarts, failing step; video ports open all or none")
}
"""
)
run_check("ControlOwnershipCheck", code)
