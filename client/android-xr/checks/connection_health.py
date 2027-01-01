#!/usr/bin/env python3
"""Check the headset's user-facing connection problem reports."""

from kotlin_harness import production, run_check


code = (
    production(
        "ConnectionHealth.kt",
        "ThermalVideoGate.kt",
        "HeatSensor.kt",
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
 val full=HeatStep.Full; val eased=HeatStep.Eased; val paused=HeatStep.Paused
 // Without a sensor: full up to the critical level, then a pause, then eased for five minutes.
 val blind=ThermalVideoGate()
 check(blind.update(3,null,0)==full)
 check(blind.update(4,null,1_000)==paused)
 check(blind.update(2,null,2_000)==paused && blind.update(2,null,2_999)==paused)
 check(blind.update(3,null,3_000)==paused) // A reheating sample restarts the cooldown.
 check(blind.update(2,null,4_000)==paused && blind.update(2,null,5_999)==paused)
 check(blind.update(-1,null,6_000)==paused) // An unknown level is not a cool one.
 check(blind.update(2,null,7_000)==paused && blind.update(2,null,9_000)==eased)
 check(blind.update(3,null,10_000)==eased && blind.update(3,null,309_999)==eased && blind.update(3,null,310_000)==full)
 // With a sensor the eased step comes before the pause, and ends only after a steady cooldown.
 val cooling=ThermalVideoGate()
 check(cooling.update(3,78.5f,0)==full && cooling.update(3,79.4f,1_000)==full)
 check(cooling.update(3,79.5f,2_000)==eased)
 check(cooling.update(3,77.5f,3_000)==eased && cooling.update(3,77.4f,4_000)==eased)
 check(cooling.update(3,77.4f,33_999)==eased && cooling.update(3,78f,34_000)==eased)
 check(cooling.update(3,77f,35_000)==eased && cooling.update(3,77f,65_000)==full)
 check(cooling.update(4,81.3f,66_000)==paused)
 check(cooling.update(4,81.3f,67_000)==paused && cooling.update(2,73f,68_000)==paused && cooling.update(2,73f,70_000)==eased)
 check(cooling.update(4,81f,71_000)==paused) // Critical always pauses, also when eased.
 val zones=java.nio.file.Files.createTempDirectory("zones").toFile()
 fun zone(name:String,type:String,temp:String?){ val d=java.io.File(zones,name); d.mkdir(); java.io.File(d,"type").writeText(type+"\\n"); temp?.let{java.io.File(d,"temp").writeText(it+"\\n")} }
 check(HeatSensor(zones).celsius()==null && HeatSensor(java.io.File(zones,"missing")).celsius()==null)
 zone("thermal_zone0","aoss-0","60000"); zone("cooling_device0","sys-therm-0","10000"); zone("thermal_zone38","sys-therm-0","74893")
 val sensor=HeatSensor(zones); check(sensor.celsius()==74.893f)
 zone("thermal_zone38","sys-therm-0","-40960"); check(sensor.celsius()==null)
 zone("thermal_zone38","sys-therm-0","broken"); check(sensor.celsius()==null)
 zones.deleteRecursively()
 println("PASS heat: eased before the pause, critical pause, eased after it, steady recovery, sensor")
 println("PASS connection problem: startup grace, never reached, lost after replies, beacon-only host, no network, non-Wi-Fi, restart reset")
}
"""
)
run_check("ConnectionHealthCheck", code)
