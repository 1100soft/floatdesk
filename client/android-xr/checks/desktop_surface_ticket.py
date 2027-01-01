#!/usr/bin/env python3
"""Check that a desktop holds its turn for a new canvas or video size to the end, and always returns it."""

from kotlin_harness import production, run_check, source_text

platform = """
internal class Surface
internal object SystemClock { var now=1000L;fun uptimeMillis()=now }
internal class DeskConnection {
    val videoSurfaceTransactions=VideoSurfaceTransactions()
    var presented:Surface?=null
    var admits=true
    fun desktopPresented(index:Int,surface:Surface)=surface===presented
    fun tryDesktopShapeUpdate(index:Int,bytes:Long,update:()->Unit):Boolean{if(admits)update();return admits}
}
"""
sources = production(
    "NativeJournal.kt", "VideoSurfaceTransactions.kt", "DesktopSurfaceTicket.kt"
)
checks = """
fun main() {
    val lines=mutableListOf<String>()
    NativeJournal.install(1,{SystemClock.now}){lines+=it.substringAfter("op=")}
    val connection=DeskConnection()
    val transactions=connection.videoSurfaceTransactions
    val first=DesktopSurfaceTicket(0,connection)
    val second=DesktopSurfaceTicket(1,connection)
    var shapes=0
    fun idleAfterSettling():Boolean {
        check(!transactions.isIdle(SystemClock.now)){"the next surface must wait until this one has settled"}
        SystemClock.now+=VideoSurfaceTransactions.SettleMs
        return transactions.isIdle(SystemClock.now)
    }

    // A refused mesh gives the turn back at once, and the wait is recorded once.
    connection.admits=false
    repeat(3){check(!first.submit(true,10L){shapes++})}
    check(shapes==0 && transactions.isIdle(SystemClock.now))
    check(lines.count{it.startsWith("queued")}==1){"$lines"}

    // From the new canvas to its first frame no other surface may change, on any desktop.
    connection.admits=true
    check(first.submit(true,10L){shapes++} && shapes==1)
    check(lines.last().startsWith("started")){"the journal line must come before the native call"}
    val canvas=Surface()
    first.bound(canvas)
    first.check()
    check(!first.submit(false,10L){shapes++} && !second.submit(false,10L){shapes++} && !second.submit(true,10L){shapes++})
    check(shapes==1)
    connection.presented=canvas
    first.check()
    check(lines.last().contains("reason=presented")){lines.last()}
    check(idleAfterSettling())

    // An existing canvas changes its shape without a turn of its own.
    check(second.submit(false,10L){shapes++} && shapes==2 && transactions.isIdle(SystemClock.now))

    // A canvas that never presents, and one whose shape fails, must not block the others forever.
    connection.presented=null
    check(second.submit(true,10L){})
    SystemClock.now+=VideoSurfaceTransactions.PresentationTimeoutMs-1
    second.check()
    check(!transactions.isIdle(SystemClock.now))
    SystemClock.now++
    second.check()
    check(lines.last().contains("reason=timeout")){lines.last()}
    check(idleAfterSettling())
    check(runCatching{first.submit(true,10L){error("native failure")}}.isFailure)
    check(!transactions.isIdle(SystemClock.now)){"a failed native call may still have changed the surface"}
    first.settle("failed")
    check(lines.last().contains("reason=failed") && idleAfterSettling())

    // A resize takes several frames. Nobody may create a surface before it ends and has settled.
    check(first.beginResize() && lines.last().startsWith("started") && lines.last().contains("operation=resize"))
    check(!first.beginResize() && !second.beginResize() && !second.submit(true,10L){shapes++} && transactions.acquire(SystemClock.now)==null)
    first.settle("resized")
    check(transactions.acquire(SystemClock.now)==null && idleAfterSettling())
    // Nor may it begin while another surface is being created.
    val pane=transactions.acquire(SystemClock.now)!!
    check(!first.beginResize())
    transactions.release(pane,SystemClock.now)
    check(!first.beginResize() && idleAfterSettling() && first.beginResize())
    first.settle("resized")
    check(idleAfterSettling())

    // Without a turn there is nothing to return.
    val count=lines.size
    first.settle("cancelled");first.check()
    check(lines.size==count)
    println("PASS desktop canvas turns: ${lines.size} journal lines")
}
"""

# The whole resize lies between taking the turn and returning it.
resize = source_text("DesktopFrameLoop.kt").split("suspend fun updateResolution")[1]
steps = [
    resize.index(step)
    for step in (
        "ticket.beginResize()",
        "connection.releaseOutput(",
        "warp.requestPixels(",
        "connection.refreshOutput(",
        'ticket.settle("resized")',
    )
]
assert steps == sorted(steps)

run_check("DesktopSurfaceTicketCheck", platform + sources + checks)
