#!/usr/bin/env python3
"""The scene reads only required joints, without materializing the SDK map entries."""

from kotlin_harness import production, run_check

platform = """
internal enum class HandJointType { PALM,WRIST,THUMB_TIP,INDEX_PROXIMAL,INDEX_TIP,MIDDLE_PROXIMAL,MIDDLE_TIP,RING_TIP,LITTLE_PROXIMAL,LITTLE_TIP,UNUSED }
internal enum class TrackingState { TRACKING,PAUSED }
internal data class Pose(val id:Int)
internal class Hand { class State(val trackingState:TrackingState,val handJoints:Map<HandJointType,Pose>) }
"""
sources = production(
    "HandJointSnapshot.kt",
)
checks = """
fun main(){
 val reads=mutableListOf<HandJointType>()
 val source=object:AbstractMap<HandJointType,Pose>(){
   override val entries:Set<Map.Entry<HandJointType,Pose>> get()=error("SDK entries must never be enumerated")
   override fun get(key:HandJointType):Pose?{reads.add(key);return Pose(key.ordinal)}
 }
 val result=snapshotHandJoints(Hand.State(TrackingState.TRACKING,source))
 check(reads==sceneHandJoints && result.keys==sceneHandJoints.toSet() && reads.size==10)
 for((key,pose) in result)check(pose.id==key.ordinal)
 reads.clear();check(snapshotHandJoints(Hand.State(TrackingState.PAUSED,source)).isEmpty() && reads.isEmpty())
 println("PASS direct scalar-map reads, exact snapshot values and paused-state idleness")
}
"""
run_check("HandSnapshotCheck", platform + sources + checks)
