#!/usr/bin/env python3
"""A desktop patch whose stream ends is started again while the same window stays selected."""

from kotlin_harness import production, run_check

checks = """
import kotlinx.coroutines.*
private class Stream(val renderer:String,val attempt:PatchAttempt,val at:Long):AutoCloseable {
 var closed=false
 override fun close(){closed=true}
}
fun main()=runBlocking {
 var renderer:String?=null
 val streams=mutableListOf<Stream>()
 val clock={System.nanoTime()/1_000_000}
 val job=launch {
  keepPatchRunning({renderer}){video,attempt->
   check(streams.all{it.closed}){"The old stream must end before the next starts"}
   Stream(video,attempt,clock()).also{streams+=it}
  }
 }
 suspend fun started(count:Int)=withTimeout(4_000){while(streams.size<count)delay(5)}
 delay(120);check(streams.isEmpty()){"There is nothing to draw on yet"}
 renderer="first";started(1)
 delay(250);check(streams.size==1 && !streams[0].closed){"A running stream is left alone"}

 // The host restarts: the stream ends, and the first attempts to reconnect are refused.
 fun fail(index:Int):Long{streams[index].attempt.failed=true;return clock()}
 streams[0].attempt.shown=true
 var failed=fail(0);started(2);check(streams[1].at-failed>=450){"The first retry must wait"}
 failed=fail(1);started(3);check(streams[2].at-failed>=950){"Repeated failures must wait longer"}

 // Once a picture was shown, a later failure starts from the short delay again.
 streams[2].attempt.shown=true
 failed=fail(2);started(4);check(streams[3].at-failed in 450..900){"A shown patch resets the delay"}

 // Reconnect replaces the renderer. That is not a failure and does not wait.
 renderer="second";val replaced=clock();started(5)
 check(streams[4].renderer=="second" && streams[4].at-replaced<400)
 job.cancelAndJoin()
 check(streams.all{it.closed} && streams.size==5){"Looking away ends the stream"}

 // An attempt that cannot even begin is repeated, too.
 var attempts=0
 val refused=launch{keepPatchRunning({"video"}){_,attempt->attempts++;attempt.failed=true;null}}
 withTimeout(3_000){while(attempts<2)delay(5)}
 refused.cancelAndJoin()
 println("Passed: an ended desktop patch starts again, with growing delays while the host is away")
}
"""

run_check(
    "PatchRestartCheck",
    production("WindowCaptureRetry.kt", "PatchRestart.kt") + checks,
    libraries=("kotlinx-coroutines-core-jvm",),
)
