#!/usr/bin/env python3
"""Check the headset's user-facing connection problem reports."""

from kotlin_harness import production, run_check


code = (
    production(
        "ConnectionHealth.kt",
        "ThermalVideoGate.kt",
    )
    + """
fun main() {
 val wifi=HeadsetNetwork.WIFI
 check(connectionProblem(2_000,0,0,0,wifi)==null) // Startup grace.
 val never=connectionProblem(4_000,0,0,0,wifi)!!
 check(never.startsWith("Can't reach the computer (4 s).") && "no packets are arriving" in never)
 check(connectionProblem(10_000,0,9_000,0,wifi)==null) // Host heartbeat is 1 s.
 val lost=connectionProblem(15_000,0,9_000,0,wifi)!!
 check(lost.startsWith("No reply from the computer for 6 s.") && "Reconnecting" in lost)
 check("visible on the network but is not answering" in connectionProblem(15_000,0,9_000,14_000,wifi)!!)
 check("no network connection" in connectionProblem(15_000,0,9_000,14_000,HeadsetNetwork.NONE)!!)
 check("not on Wi-Fi" in connectionProblem(15_000,0,0,0,HeadsetNetwork.OTHER)!!)
 check("USB cable is connected" in connectionProblem(15_000,0,9_000,14_000,HeadsetNetwork.USB)!!)
 check(connectionProblem(21_000,20_000,9_000,0,wifi)==null) // A restart resets the clock.
 check(!outputNeedsRecovery(false, 0, 1000))
 check(outputNeedsRecovery(true, 999, 1000)) // A frame left over from before sleep is insufficient.
 check(!outputNeedsRecovery(true, 1000, 1000))
 val cooling=ThermalVideoGate()
 check(!cooling.update(3,0))
 check(cooling.update(4,1000))
 check(cooling.update(2,2000) && cooling.update(2,2_999))
 check(cooling.update(3,3_000)) // A reheating sample restarts the cooldown.
 check(cooling.update(2,4_000) && cooling.update(2,5_999))
 check(!cooling.update(2,6_000))
 println("PASS thermal critical pause and sustained recovery")
 println("PASS connection problem: startup grace, never reached, lost after replies, beacon-only host, no network, non-Wi-Fi, restart reset")
}
"""
)
run_check("ConnectionHealthCheck", code)
