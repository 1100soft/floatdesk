#!/usr/bin/env python3
"""App-owned node submissions suppress no-ops, and invalidate around system movement."""

from kotlin_harness import production, run_check

platform = """
internal data class Vector3(val x:Float,val y:Float,val z:Float)
internal data class Pose(val x:Float=0f)
internal class Entity{
 var isDisposed=false
 var parentWrites=0;var poseWrites=0;var scaleWrites=0;var alphaWrites=0;var enabledWrites=0
 var parent:Entity?=null;set(v){field=v;parentWrites++}
 fun setPose(p:Pose){poseWrites++}
 fun setScale(v:Float){scaleWrites++}
 fun setScale(v:Vector3){scaleWrites++}
 fun setAlpha(v:Float){alphaWrites++}
 fun setEnabled(v:Boolean){enabledWrites++}
}
"""
sources = production(
    "NativeNodeState.kt",
    "NativeJournal.kt",
)
checks = """
fun main(){
 val e=Entity();val parent=Entity();val s=NativeNodeState(e)
 check(e.liveOrNull()===e);parent.isDisposed=true;check(parent.liveOrNull()==null);parent.isDisposed=false
 repeat(1000){s.parent(parent);s.pose(Pose());s.scale(1f);s.alpha(.5f);s.enabled(true)}
 check(e.parentWrites==1 && e.poseWrites==1 && e.scaleWrites==1 && e.alphaWrites==1 && e.enabledWrites==1)
 s.pose(Pose(1f));s.scale(Vector3(1f,2f,1f));s.enabled(false)
 check(e.poseWrites==2 && e.scaleWrites==2 && e.enabledWrites==2)
 s.invalidate();s.parent(parent);s.pose(Pose(1f));s.scale(Vector3(1f,2f,1f));s.alpha(.5f);s.enabled(false)
 check(e.parentWrites==2 && e.poseWrites==3 && e.scaleWrites==3 && e.alphaWrites==2 && e.enabledWrites==3)
 println("PASS identical node updates submit once; real changes and native-manipulation invalidation still submit")
}
"""
run_check("NativeUpdatesCheck", platform + sources + checks)
