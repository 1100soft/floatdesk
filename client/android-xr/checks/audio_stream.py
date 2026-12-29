#!/usr/bin/env python3
"""Check the order, reserve and recovery of desktop sound with a simulated speaker."""

from kotlin_harness import production, run_check


code = (
    production("AudioJitterBuffer.kt")
    + """
private fun packet(sequence: Int, ssrc: Int = 1, type: Int = 111): ByteArray =
 ByteBuffer.allocate(14).put(0x80.toByte()).put(type.toByte()).putShort(sequence.toShort()).putInt(0)
  .putInt(ssrc).putShort(sequence.toShort()).array()
private fun AudioJitterBuffer.push(sequence: Int, ssrc: Int = 1) = packet(sequence,ssrc).let { push(it,it.size) }
private fun number(payload: ByteArray?): Int? = payload?.let {
 if (it === AudioJitterBuffer.Silence) -1 else ByteBuffer.wrap(it).getShort().toInt() and 0xFFFF
}
private fun AudioJitterBuffer.next(queuedMs: Int = 40) = number(take(queuedMs))

/** The loop of AudioPlayer in steps of 1 ms: packets arrive at given times, and a speaker plays. */
private class Speaker(arrivals: List<Pair<Int,Int>>) {
 val heard = mutableListOf<Int>()
 var silentMs = 0; var mostHeldMs = 0
 init {
  val buffer = AudioJitterBuffer(); val due = arrivals.sortedBy { it.first }.toMutableList()
  var queued = 0; var newest = -1
  for (now in 0..due.last().first + 300) {
   while (due.isNotEmpty() && due[0].first <= now) { newest = maxOf(newest,due[0].second); buffer.push(due.removeAt(0).second) }
   while (queued < 40) { heard += buffer.next(queued) ?: break; queued += 20 }
   if (queued > 0) queued-- else if (heard.isNotEmpty() && due.isNotEmpty()) silentMs++
   heard.lastOrNull { it >= 0 }?.let { mostHeldMs = maxOf(mostHeldMs,(newest-it)*20+queued) }
  }
 }
}

fun main() {
 // The same bytes as in crates/protocol/src/audio.rs.
 val fixture = intArrayOf(0x80,111,0,1,0,0,3,0xC0,0xA0,0xD1,0,1,0xFC,2).map { it.toByte() }.toByteArray()
 AudioJitterBuffer().run {
  for (sequence in 1..4) push(fixture.copyOf().also { it[3] = sequence.toByte() },fixture.size)
  check(take(0)!!.toList() == listOf(0xFC.toByte(),2.toByte()))
 }
 // Sound waits for the reserve, and then plays in order whatever the order of arrival.
 AudioJitterBuffer().run {
  push(5); push(8); check(next(0) == 5) { "the span of the reserve counts, not the packets" }
  push(7); push(6); push(6); check(next() == 6 && next() == 7 && next() == 8 && next() == null)
  push(5); check(next() == null) { "a packet was played after its turn" }
  push(10); check(next(30) == null) { "gave up a packet that could still come" }
  push(9); check(next(30) == 9 && next(30) == 10)
  push(12); check(next(10) == -1 && next() == 12) { "a lost packet must keep its length" }
 }
 AudioJitterBuffer().run { push(1); push(2); push(3); check(next(0) == null); push(4); check(next(0) == 1) }
 // Numbers wrap around, and a new capture on the host starts anywhere.
 AudioJitterBuffer().run {
  for (n in 65534..65538) push(n and 0xFFFF)
  check(List(5) { next() }.filterNotNull() == listOf(65535,0,1,2)) { "the reserve starts at the newest packets" }
  for (n in 3..70_000) { push(n and 0xFFFF); check(next() == n and 0xFFFF) }
  for (n in 9..12) push(n,ssrc=2); check(next() == 9)
  for (n in 5000..5003) push(n,ssrc=2); check(next() == 5000)
 }
 // Other packets are ignored.
 AudioJitterBuffer().run {
  repeat(4) { packet(it,type=96).let { p -> push(p,p.size) }; push(packet(it),12); push(ByteArray(0),0) }
  check(next(0) == null)
 }
 // Uneven arrival up to 35 ms is inaudible.
 val uneven = java.util.Random(4)
 Speaker(List(500) { it*20+uneven.nextInt(36) to it }).run {
  check(silentMs == 0 && heard == (0..499).toList()) { "$silentMs ms of silence, lost ${heard.count { it < 0 }}" }
 }
 // After a stall whose packets all arrive at once, sound is as close to the picture as before.
 Speaker(List(300) { (if (it in 100..150) 3000 else it*20) to it }).run {
  check(heard.takeLast(100) == (200..299).toList())
  check(heard.none { it in 100..146 }) { "old sound was played late" }
 }
 // One packet in twenty is lost: every other one is heard, at its time.
 Speaker(List(400) { it*20 to it }.filter { it.second%20 != 10 }).run {
  check(silentMs == 0 && heard.filter { it >= 0 } == (0..399).filter { it%20 != 10 })
  check(heard.count { it == -1 } == 20)
 }
 // A host whose clock is 1 % fast never gets far ahead, and a slow one costs short pauses.
 Speaker(List(3000) { it*99/5 to it }).run { check(mostHeldMs <= 260) { "$mostHeldMs ms behind" } }
 Speaker(List(3000) { it*101/5 to it }).run { check(silentMs < 3000*20/50) { "$silentMs ms of silence" } }
 println("PASS desktop sound: wire format, order, reserve, loss, wraparound, new captures, stalls and clock drift")
}
"""
)
run_check("AudioStreamCheck", code)
