//! Handlers for the fixed binary control packets.
use super::control::Session;
use super::pointer::{click_position, is_newer, pointer_position, Contact};
use super::shared::{lock, read, write};
use super::transport::{send_hello, send_layout};
use floatdesk_protocol::ControlPacket;
use std::net::SocketAddr;
use std::sync::atomic::Ordering;
use std::time::Instant;

impl Session<'_> {
    /// Hellos and keyframe requests are accepted from any peer. Everything else needs the
    /// connected client.
    pub(super) fn handle_datagram(&mut self, packet: ControlPacket, from: SocketAddr) {
        match packet {
            ControlPacket::ClientHello {
                name,
                video_port,
                audio_port,
            } => {
                self.accept_client(&name, video_port, from);
                self.shared.set_audio_port(from, audio_port);
            }
            ControlPacket::PointerMove {
                monitor_index,
                norm_x,
                norm_y,
                sequence,
                left_down,
            } => {
                let contact = Contact {
                    monitor: monitor_index,
                    x: norm_x,
                    y: norm_y,
                    sequence,
                };
                self.move_pointer(contact, left_down, from);
            }
            ControlPacket::PointerClick {
                monitor_index,
                norm_x,
                norm_y,
                button,
                sequence,
            } => {
                let contact = Contact {
                    monitor: monitor_index,
                    x: norm_x,
                    y: norm_y,
                    sequence,
                };
                self.click(contact, button, from);
            }
            ControlPacket::TouchpadState {
                fingers,
                x,
                y,
                sequence,
            } => self.touch(fingers, x, y, sequence, from),
            ControlPacket::VideoNack {
                monitor_index,
                ssrc,
                sequence,
            } => self.repair_video(monitor_index, ssrc, sequence, from),
            ControlPacket::KeyframeRequest {
                monitor_index: 0xff,
            } => self.shared.request_all_keyframes(),
            ControlPacket::KeyframeRequest { monitor_index } => {
                if let Some(stream) = self.shared.streams().get(usize::from(monitor_index)) {
                    stream.keyframe_requested.store(true, Ordering::Relaxed);
                }
            }
            ControlPacket::Goodbye => self.disconnect_client(from),
            _ => {}
        }
    }

    fn accept_client(&mut self, name: &str, video_port: u16, from: SocketAddr) {
        let repeated = read(&self.shared.client)
            .as_ref()
            .is_some_and(|current| current.control == from && current.video_port == video_port);
        if repeated {
            return;
        }
        tracing::info!(%from, %name, video_port, "client hello");
        self.pointer.release();
        self.shared.connect(from, video_port);
        send_hello(&self.shared, &self.socket, &self.hellos);
        send_layout(&self.shared, &self.socket, &self.hellos);
    }

    fn disconnect_client(&mut self, from: SocketAddr) {
        if !self.shared.is_client(from) {
            return;
        }
        self.pointer.release();
        tracing::info!(%from, "client goodbye");
        self.shared.disconnect();
    }

    fn move_pointer(&mut self, contact: Contact, left_down: bool, from: SocketAddr) {
        let mut client = write(&self.shared.client);
        let first = client
            .as_ref()
            .is_some_and(|client| client.pointer_sequence.is_none());
        let Some((x, y)) = pointer_position(&mut client, &self.monitors, from, contact) else {
            return;
        };
        match self.pointer.move_pointer(x, y, left_down) {
            Ok(()) if first => tracing::info!("remote pointer control active"),
            Err(error) => tracing::warn!(%error,"pointer move failed"),
            _ => {}
        }
    }

    /// Click at a contact. Repeats of a click already processed are ignored.
    fn click(&mut self, contact: Contact, button: u8, from: SocketAddr) {
        let mut client = write(&self.shared.client);
        let Some((x, y)) = click_position(&mut client, &self.monitors, from, contact) else {
            return;
        };
        let started = Instant::now();
        if let Err(error) = self.pointer.click(x, y, button) {
            tracing::warn!(%error,"mouse click failed");
        } else {
            tracing::info!(
                sequence = contact.sequence,
                button,
                elapsed_us = started.elapsed().as_micros(),
                "remote click processed"
            );
        }
    }

    fn touch(&mut self, fingers: u8, x: f32, y: f32, sequence: u32, from: SocketAddr) {
        let mut client = write(&self.shared.client);
        let Some(client) = client.as_mut().filter(|client| client.control == from) else {
            return;
        };
        if !is_newer(sequence, client.touchpad_sequence) {
            return;
        }
        client.touchpad_sequence = Some(sequence);
        if let Err(error) = self.pointer.touch(fingers, x, y) {
            tracing::warn!(%error,"touchpad input failed");
        }
    }

    /// Resend a cached RTP packet. The protocol decoder bounds `monitor`.
    fn repair_video(&mut self, monitor: u8, ssrc: u32, sequence: u16, from: SocketAddr) {
        let stream = self.shared.stream(monitor);
        if !self.shared.is_client(from)
            || !stream.active.load(Ordering::Relaxed)
            || stream.ssrc.load(Ordering::Relaxed) != ssrc
            || !lock(&self.shared.repair_budget).take()
        {
            return;
        }
        let cached = lock(&self.shared.repairs)
            .iter()
            .rev()
            .find(|p| {
                p.monitor == monitor && p.ssrc == ssrc && p.sequence == sequence && p.peer == from
            })
            .cloned();
        if let Some(packet) = cached {
            if self.socket.send_to(&packet.bytes, packet.dest).is_ok() {
                self.shared.video.repaired.fetch_add(1, Ordering::Relaxed);
            }
        }
    }
}
