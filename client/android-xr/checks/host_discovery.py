#!/usr/bin/env python3
"""Choose between the addresses of a host without weakening reply-address matching."""

from kotlin_harness import production, run_check


code = (
    production(
        "HostDiscovery.kt",
    )
    + """
/** Beacons of both ways, one each second, from [from] up to [now]. */
private fun HostDiscovery.beacons(from: Int, now: Int, vararg ways: InetSocketAddress) {
 for(second in from..now) for(way in ways) observe(way,"computer",second*1000L)
}
private fun checkCable() {
 val wifi=InetSocketAddress("192.168.1.98",47000);val usb=InetSocketAddress("127.0.0.1",47000);val stranger=InetSocketAddress("127.0.0.1",47000)
 // At the start the cable wins, whichever beacon came first.
 HostDiscovery(usb).run { beacons(0,0,wifi,usb); check(select(null,false,0)==usb) }
 // A cable that is plugged in later takes over a healthy session, but only once it is steady.
 HostDiscovery(usb).run {
  beacons(0,5,wifi); check(select(null,false,5000)==wifi); check(select(wifi,true,5000)==wifi)
  beacons(6,7,wifi,usb); check(select(wifi,true,7000)==wifi) { "moved to a cable after two beacons" }
  beacons(8,8,wifi,usb); check(select(wifi,true,8000)==usb)
  check(select(usb,true,9000)==usb)
  // Unplugged: back to Wi-Fi at once, although the last reply is recent.
  withdraw(usb); check(select(usb,true,9010)==wifi)
  // A loose contact has to prove itself again.
  beacons(10,10,wifi,usb); check(select(wifi,true,10_000)==wifi)
  observe(usb,"computer",14_000);observe(wifi,"computer",14_000)
  check(select(wifi,true,14_000)==wifi) { "a gap counted as steady" }
 }
 // Without Wi-Fi an unplugged session waits, takes Wi-Fi when it appears, or the cable when it returns.
 HostDiscovery(usb).run {
  beacons(0,0,usb); check(select(null,false,0)==usb)
  withdraw(usb); check(select(usb,true,100)==usb)
  observe(wifi,"computer",200); check(select(usb,true,200)==wifi)
 }
 HostDiscovery(usb).run {
  beacons(0,0,usb); select(null,false,0); withdraw(usb); beacons(5,5,usb)
  check(select(usb,true,5000)==usb); beacons(6,6,wifi); check(select(usb,true,6000)==usb)
 }
 // A cable that announces the host but gets no replies is left, and cannot take the session back soon.
 HostDiscovery(usb).run {
  beacons(0,3,wifi,usb); check(select(null,false,0)==usb); check(select(usb,false,3000)==wifi)
  beacons(4,20,wifi,usb); check(select(wifi,true,20_000)==wifi)
  beacons(21,34,wifi,usb); check(select(wifi,true,34_000)==usb)
 }
 // The cable of another computer is not used for this one.
 HostDiscovery(usb).run {
  beacons(0,0,wifi); check(select(null,false,0)==wifi)
  for(second in 1..9) { observe(stranger,"other",second*1000L); observe(wifi,"computer",second*1000L) }
  check(select(wifi,true,9000)==wifi && select(wifi,false,9000)==wifi)
 }
}
fun main() {
 val wifi=InetSocketAddress("192.168.1.98",47000);val ethernet=InetSocketAddress("192.168.1.137",47000);val stranger=InetSocketAddress("192.168.1.2",47000)
 val discovery=HostDiscovery()
 discovery.observe(wifi,"computer",0);discovery.observe(ethernet,"computer",1);discovery.observe(stranger,"another computer",2)
 check(discovery.select(null,false,2)==wifi)
 check(discovery.select(wifi,false,2000)==wifi)
 check(discovery.select(wifi,false,2502)==ethernet) // Reply source differs from first beacon: retry the other advertised interface.
 check(discovery.select(ethernet,true,6000)==ethernet) // A healthy connection stays bound.
 check(discovery.select(ethernet,false,6001)==wifi)
 discovery.observe(ethernet,"computer",12000)
 check(discovery.select(wifi,false,12000)==ethernet) // Expired interfaces cannot trap retries.
 discovery.clear();check(discovery.select(null,false,13000)==null)
 discovery.observe(stranger,"another computer",13000)
 check(discovery.select(wifi,false,13001)==wifi) // No same-name advertisement: do not switch to another machine.
 // A host selected by its reply can learn its name from a later beacon.
 val lateBeacon=HostDiscovery()
 check(lateBeacon.select(wifi,true,0)==wifi)
 lateBeacon.observe(wifi,"computer",500);lateBeacon.observe(ethernet,"computer",501)
 check(lateBeacon.select(wifi,true,1000)==wifi)
 check(lateBeacon.select(wifi,false,2500)==ethernet)
 checkCable()
 // Actual UDP: wildcard server replies from .1 although the first advertised address is .2.
 java.net.DatagramSocket(0,java.net.InetAddress.getByName("0.0.0.0")).use { server->
  java.net.DatagramSocket(0,java.net.InetAddress.getByName("127.0.0.1")).use { client->
   server.soTimeout=1000;client.soTimeout=1000
   val preferred=InetSocketAddress("127.0.0.2",server.localPort);val replying=InetSocketAddress("127.0.0.1",server.localPort)
   val routes=HostDiscovery();routes.observe(preferred,"host",0);routes.observe(replying,"host",0)
   var selected=routes.select(null,false,0)!!
   fun exchange():Boolean {
    client.send(java.net.DatagramPacket(byteArrayOf(1),1,selected))
    val request=java.net.DatagramPacket(ByteArray(8),8);server.receive(request)
    server.send(java.net.DatagramPacket(byteArrayOf(2),1,request.socketAddress))
    val response=java.net.DatagramPacket(ByteArray(8),8);client.receive(response)
    return response.socketAddress==selected
   }
   check(!exchange())
   selected=routes.select(selected,false,2500)!!
   check(selected==replying && exchange())
  }
 }
 println("PASS real asymmetric UDP reply/retry; cable preference, steadiness, withdrawal and failure; dual-interface retry, stable healthy peer, stale-candidate expiry, unrelated-host isolation and disconnect reset")
}
"""
)
run_check("HostDiscoveryCheck", code)
