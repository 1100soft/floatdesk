#!/usr/bin/env python3
"""Compile the production native lifecycle journal whole and check ordering, bounds and rate limits."""
from pathlib import Path
import subprocess
import sys
import tempfile

source=Path(__file__).parents[1]/'app/src/main/java/dev/floatdesk/client/NativeJournal.kt'
main='''package dev.floatdesk.client

fun main() {
    var now=1000L
    val lines=mutableListOf<String>()
    NativeJournal.install(4242,{now}){lines.add(it)}
    val tag=NativeTag("pane:7",owner=0x3a00001L,child=0x3a00042L,generation=3,curved=true)
    var seen=""
    NativeJournal.native(tag,"create","target=video"){seen=lines.last()}
    check(seen==lines.last() && seen.contains("op=create")) // Recorded before the native call runs.
    for(field in listOf("t=1000","pid=4242","thread=","pane=pane:7","owner=${0x3a00001L}","child=${0x3a00042L}","gen=3","mode=curved","target=video"))
        check(seen.contains(field)){"missing $field in $seen"}

    var calls=0
    repeat(10){NativeJournal.enabled(tag,"video",true){calls++}}
    check(calls==10 && lines.count{it.contains("op=enabled")}==1)
    NativeJournal.enabled(tag,"video",false){calls++}
    check(calls==11 && lines.count{it.contains("op=enabled")}==2)
    NativeJournal.enabled(tag.copy(generation=4),"video",false){calls++}
    check(lines.count{it.contains("op=enabled")}==3) // A new surface generation logs its first state.

    val before=lines.size
    var details=0
    NativeJournal.shape(tag,"mesh",960){details++; "cutouts=0->1"}
    check(lines.size==before+1 && lines.last().contains("op=shape") && lines.last().contains("vertices=960"))
    check(lines.last().endsWith("cutouts=0->1"))
    repeat(100){NativeJournal.shape(tag,"mesh",960){details++; "unexpected"}}
    check(details==1)
    check(lines.size==before+2 && lines.last().contains("op=shape-summary") && lines.last().contains("pane:7=1"))
    now+=NativeJournal.SummaryIntervalMs-1
    repeat(50){NativeJournal.shape(tag,"mesh",960)}
    check(lines.size==before+2) // At most one summary per interval.
    now+=1
    NativeJournal.shape(tag,"mesh",960)
    check(lines.size==before+3 && lines.last().contains("pane:7=150"))
    NativeJournal.shape(tag,"mesh",1200)
    check(lines.last().contains("op=shape ") && lines.last().contains("vertices=1200"))
    NativeJournal.shape(tag.copy(generation=5),"mesh",1200)
    check(lines.last().contains("gen=5") && lines.last().contains("op=shape "))

    val retire=NativeJournal.videoAllocated(tag)
    val release=NativeJournal.videoAllocated(tag.copy(generation=4))
    check(lines.last().contains("live=2 retired=0 released=0"))
    check(NativeJournal.videoCounts()==NativeVideoCounts(2,0,0))
    retire(true)
    check(lines.last().contains("live=1 retired=1 released=0"))
    release(false)
    val counts=lines.last()
    check(counts.contains("live=0 retired=1 released=1"))
    check(NativeJournal.videoCounts()==NativeVideoCounts(0,1,1))
    val countLines=lines.size
    retire(true);release(false)
    check(lines.size==countLines)

    repeat(NativeJournal.Capacity*3){NativeJournal.record(NativeTag("churn"),"create","i=$it")}
    val recent=NativeJournal.recent()
    check(recent.size==NativeJournal.Capacity && recent.last().endsWith("i=${NativeJournal.Capacity*3-1}"))
    println("Passed: journal records before native calls, carries pane/owner/child/generation/mode, logs visibility and shape changes only, summarizes repeats once per interval and keeps a bounded ring")
}
'''
lib=Path(sys.argv[1]);stdlib=next(lib.glob('kotlin-stdlib-*.jar'))
with tempfile.TemporaryDirectory(prefix='floatdesk-journal-') as temp:
    code=Path(temp)/'NativeJournalCheck.kt';code.write_text(main)
    subprocess.run(['java','-cp',str(lib/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',str(stdlib),'-d',temp,str(code),str(source)],check=True)
    subprocess.run(['java','-cp',temp+':'+str(stdlib),'dev.floatdesk.client.NativeJournalCheckKt'],check=True)
print('Passed: native journal')
