//! Outgoing control datagrams and LAN discovery.
use super::shared::{read, Shared};
use floatdesk_protocol::{ControlPacket, LayoutEntry, MonitorHello, BEACON_PORT};
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};

/// Control datagrams are best effort: state is resent every second and requests are retried.
pub(super) fn send_bytes(socket: &UdpSocket, bytes: &[u8], to: SocketAddr) {
    if let Err(error) = socket.send_to(bytes, to) {
        tracing::debug!(%to, size = bytes.len(), "control send: {error}");
    }
}
pub(super) fn send(socket: &UdpSocket, packet: &ControlPacket, to: SocketAddr) {
    send_bytes(socket, &packet.encode(), to);
}
pub(super) fn json_packet(value: &serde_json::Value) -> ControlPacket {
    ControlPacket::Workspace {
        json: value.to_string(),
    }
}
pub(super) fn send_json(socket: &UdpSocket, value: &serde_json::Value, to: SocketAddr) {
    send(socket, &json_packet(value), to);
}

/// Tell the client that capture is about to change, or that it is current again.
pub(super) fn send_reload(shared: &Shared, socket: &UdpSocket, reloading: bool) {
    if let Some(to) = shared.client_address() {
        send(socket, &ControlPacket::StreamState { reloading }, to);
    }
}

/// Tell the client which streams exist, with the video ports it asked for.
pub(super) fn send_hello(shared: &Shared, socket: &UdpSocket, hellos: &[MonitorHello]) {
    let Some(client) = read(&shared.client).clone() else {
        return;
    };
    let monitors = hellos
        .iter()
        .map(|hello| MonitorHello {
            port: client.monitor_port(hello.index),
            ..hello.clone()
        })
        .collect();
    let packet = ControlPacket::HostHello {
        session_id: shared.session_id,
        monitors,
    };
    send(socket, &packet, client.control);
}

/// Tell the client the sizes of the streams. The positions are always 0.
pub(super) fn send_layout(shared: &Shared, socket: &UdpSocket, hellos: &[MonitorHello]) {
    let Some(to) = shared.client_address() else {
        return;
    };
    let packet = ControlPacket::Layout {
        monitors: hellos
            .iter()
            .map(|hello| LayoutEntry {
                index: hello.index,
                x: 0,
                y: 0,
                width: hello.width,
                height: hello.height,
            })
            .collect(),
    };
    send(socket, &packet, to);
}

/// Announce the host in all local networks, so that clients find it.
pub(super) fn send_beacon(listen_port: u16) {
    let bound = UdpSocket::bind("0.0.0.0:0").and_then(|socket| {
        socket.set_broadcast(true)?;
        Ok(socket)
    });
    let socket = match bound {
        Ok(socket) => socket,
        Err(error) => {
            tracing::debug!("discovery beacon: {error}");
            return;
        }
    };
    let packet = ControlPacket::Beacon {
        listen_port,
        name: host_name(),
    }
    .encode();
    for address in broadcast_targets() {
        send_bytes(&socket, &packet, address);
    }
}

pub(super) fn host_name() -> String {
    let mut buffer = [0u8; 64];
    let rc = unsafe { libc::gethostname(buffer.as_mut_ptr() as *mut libc::c_char, buffer.len()) };
    if rc != 0 {
        return "floatdesk".into();
    }
    let end = buffer
        .iter()
        .position(|byte| *byte == 0)
        .unwrap_or(buffer.len());
    String::from_utf8_lossy(&buffer[..end]).into_owned()
}

/// The broadcast addresses of all IPv4 networks, and the general one.
fn broadcast_targets() -> Vec<SocketAddr> {
    let mut targets = vec![SocketAddr::from(([255, 255, 255, 255], BEACON_PORT))];
    unsafe {
        let mut interfaces: *mut libc::ifaddrs = std::ptr::null_mut();
        if libc::getifaddrs(&mut interfaces) != 0 {
            return targets;
        }
        let mut cursor = interfaces;
        while !cursor.is_null() {
            let interface = &*cursor;
            if !interface.ifa_addr.is_null()
                && (*interface.ifa_addr).sa_family == libc::AF_INET as libc::sa_family_t
                && !interface.ifa_netmask.is_null()
            {
                let address = &*(interface.ifa_addr as *const libc::sockaddr_in);
                let mask = &*(interface.ifa_netmask as *const libc::sockaddr_in);
                let ip = u32::from_be(address.sin_addr.s_addr);
                let netmask = u32::from_be(mask.sin_addr.s_addr);
                if ip != 0 && netmask != 0 && ip != u32::from(Ipv4Addr::LOCALHOST) {
                    let broadcast = Ipv4Addr::from(ip | !netmask);
                    targets.push(SocketAddr::from((broadcast, BEACON_PORT)));
                }
            }
            cursor = interface.ifa_next;
        }
        libc::freeifaddrs(interfaces);
    }
    targets.sort_by_key(|address| address.to_string());
    targets.dedup();
    targets
}
