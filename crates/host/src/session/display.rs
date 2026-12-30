//! Display management: client commands, the worker that applies them, and the stream and
//! status updates that follow a changed arrangement.
use super::control::Session;
use super::shared::write;
use super::streaming::{launch_streams, source_hellos, stop_streams};
use super::transport::{send, send_hello, send_reload};
use super::Source;
use crate::error::{Error, Result};
use crate::platform::x11::monitor_pool::{desktop_rect, MonitorPool};
use crate::platform::x11::notify_layout_clients;
use floatdesk_protocol::ControlPacket;
use serde_json::Value;
use std::net::SocketAddr;
use std::sync::atomic::Ordering;
use std::thread::{self, JoinHandle};
use std::time::Instant;

/// Re-read the displays without changing them.
const REFRESH: u8 = 0;
const ADD: u8 = 1;
/// Move an output. Its new position travels in the width and height fields.
const MOVE: u8 = 4;
/// Apply a complete named arrangement. Actions from here on do not name one output.
const ARRANGE: u8 = 5;
const LAST_ACTION: u8 = 7;

/// A request of the client to change the displays, from either packet format.
pub(super) struct DisplayCommand {
    pub request_id: u32,
    pub action: u8,
    /// Position in the current source list.
    pub index: usize,
    pub width: u16,
    pub height: u16,
    /// Rows of the arrangement. Null for every other action.
    pub positions: Value,
}
impl DisplayCommand {
    /// Read a JSON request. A screen is named there, because its index may have changed since. None
    /// if a field is missing or out of range.
    pub fn parse(value: &Value, sources: &[Source]) -> Option<Self> {
        let request_id = u32::try_from(value["requestId"].as_u64()?).ok()?;
        let action = u8::try_from(value["action"].as_u64()?)
            .ok()
            .filter(|action| *action <= LAST_ACTION)?;
        let index = if matches!(action, REFRESH | ADD) || action >= ARRANGE {
            0
        } else {
            let name = value["name"].as_str();
            sources.iter().position(|(n, _)| Some(n.as_str()) == name)?
        };
        let extent = |field: &Value| match action {
            ARRANGE.. => Some(0),
            // Positions are signed. The pool reads them back with the same cast.
            MOVE => Some(i16::try_from(field.as_i64()?).ok()? as u16),
            _ => u16::try_from(field.as_u64()?).ok(),
        };
        Some(Self {
            request_id,
            action,
            index,
            width: extent(&value["width"])?,
            height: extent(&value["height"])?,
            positions: if action == ARRANGE {
                value["positions"].clone()
            } else {
                Value::Null
            },
        })
    }
}

/// A display change in progress. It can take seconds, so it runs beside the control loop.
pub(super) struct DisplayJob {
    peer: SocketAddr,
    request_id: u32,
    worker: JoinHandle<(MonitorPool, Result<()>)>,
}

impl Session<'_> {
    /// At most one change runs at a time. A command that arrives during one is dropped,
    /// and the client's retry runs or replays it later.
    pub(super) fn handle_display_command(
        &mut self,
        command: DisplayCommand,
        from: SocketAddr,
    ) -> Result<()> {
        if !self.shared.is_client(from)
            || self.replay(from, command.request_id)
            || self.display_job.is_some()
        {
            return Ok(());
        }
        if command.action != REFRESH && self.pool.is_some() {
            self.start_display_job(command, from);
            return Ok(());
        }
        let result = match self.pool.as_deref().map(MonitorPool::sources) {
            Some(Ok(sources)) => {
                self.sources = sources;
                self.update_streams()?;
                Ok(())
            }
            Some(Err(error)) => Err(error),
            None if command.action == REFRESH => Ok(()),
            None => Err(Error::Msg("Display management requires --existing".into())),
        };
        self.finish_display_command(from, command.request_id, result);
        Ok(())
    }

    /// Change the displays on a worker thread, because that can take seconds. The worker owns the
    /// pool until [`Self::finish_display_job`] takes it back.
    fn start_display_job(&mut self, command: DisplayCommand, from: SocketAddr) {
        let Some(owner) = self.pool.as_deref_mut() else {
            return;
        };
        let mut pool = std::mem::replace(owner, MonitorPool::new());
        let sources = self.sources.clone();
        let request_id = command.request_id;
        self.pointer.release();
        send_reload(&self.shared, &self.socket, true);
        let worker = thread::spawn(move || {
            let result = if command.action == ARRANGE {
                pool.apply_arrangement(&command.positions)
            } else {
                pool.apply(
                    command.action,
                    command.index,
                    command.width,
                    command.height,
                    &sources,
                )
            };
            (pool, result)
        });
        self.display_job = Some(DisplayJob {
            peer: from,
            request_id,
            worker,
        });
    }

    /// Once the worker is done, take over the new screens and answer the client.
    pub(super) fn finish_display_job(&mut self) -> Result<()> {
        let Some(job) = self.display_job.take_if(|job| job.worker.is_finished()) else {
            return Ok(());
        };
        let (finished, applied) = job
            .worker
            .join()
            .map_err(|_| Error::Msg("Display worker panicked".into()))?;
        let sources = finished.sources();
        if let Some(owner) = self.pool.as_deref_mut() {
            *owner = finished;
        }
        let result = match sources {
            Ok(sources) => {
                self.sources = sources;
                applied
            }
            Err(error) => Err(error),
        };
        self.update_streams()?;
        self.topology_epoch = Instant::now();
        self.finish_display_command(job.peer, job.request_id, result);
        Ok(())
    }

    /// Wait for a running change at shutdown, so the pool still owns its outputs.
    pub(super) fn recover_display_pool(&mut self) {
        let Some(job) = self.display_job.take() else {
            return;
        };
        match (job.worker.join(), self.pool.as_deref_mut()) {
            (Ok((finished, _)), Some(owner)) => *owner = finished,
            (Err(_), _) => tracing::error!("Display worker panicked"),
            _ => {}
        }
    }

    fn finish_display_command(&mut self, to: SocketAddr, request_id: u32, result: Result<()>) {
        let ok = result.is_ok();
        let message = result.map_or_else(|error| error.to_string(), |()| "Displays ready".into());
        let status = self.display_status(request_id, ok, message);
        self.reply(to, request_id, &status);
        self.publish_workspace(to, request_id);
    }

    /// Follow an arrangement changed outside Floatdesk.
    pub(super) fn apply_topology_change(&mut self) -> Result<()> {
        let Ok(change) = self.topology.try_recv() else {
            return Ok(());
        };
        if self.display_job.is_some() {
            return Ok(());
        }
        if change.observed <= self.topology_epoch || change.sources == self.sources {
            send_reload(&self.shared, &self.socket, false);
            return Ok(());
        }
        tracing::info!("desktop arrangement changed; reconfiguring capture");
        self.pointer.release();
        send_reload(&self.shared, &self.socket, true);
        self.sources = change.sources;
        self.update_streams()?;
        if let Some(client) = self.shared.client_address() {
            let status = self.display_status(0, true, "Desktop arrangement updated".into());
            send(&self.socket, &status, client);
        }
        Ok(())
    }

    /// Match the capture to `sources`. Streams restart only when the desktop bounds changed.
    fn update_streams(&mut self) -> Result<()> {
        if let Err(error) = notify_layout_clients() {
            tracing::warn!(%error,"Could not notify desktop layout consumers")
        }
        *write(&self.shared.screens) = self.sources.iter().map(|(_, rect)| *rect).collect();
        let next = vec![desktop_rect(&self.sources)?];
        if next == self.monitors {
            send_reload(&self.shared, &self.socket, false);
            return Ok(());
        }
        stop_streams(&self.shared, &mut self.stream_threads);
        self.monitors = next;
        self.hellos = source_hellos(&self.monitors, &self.sources);
        for rect in &self.monitors {
            let stream = self.shared.stream(rect.index);
            stream.active.store(true, Ordering::Relaxed);
        }
        self.stream_threads = launch_streams(&self.shared, &self.monitors, &self.hellos, self.opts);
        send_hello(&self.shared, &self.socket, &self.hellos);
        Ok(())
    }

    /// The binary answer to a display request, also for older clients.
    fn display_status(&self, request_id: u32, ok: bool, message: String) -> ControlPacket {
        let pool = self.pool.as_deref();
        // MonitorStatus describes at most six screens.
        let sources = &self.sources[..self.sources.len().min(6)];
        let (names, roles, primary) =
            pool.map_or((Vec::new(), Vec::new(), 0), |p| p.identity(sources));
        ControlPacket::MonitorStatus {
            request_id,
            names,
            roles,
            primary,
            ok,
            available: pool.map_or(0, MonitorPool::capacity),
            owned: pool.map_or(0, |p| p.owned_mask(sources)),
            // X11 screen coordinates and sizes fit 16 bits.
            screens: sources
                .iter()
                .map(|(_, r)| (r.width as u16, r.height as u16))
                .collect(),
            positions: sources
                .iter()
                .map(|(_, r)| (r.x as i16, r.y as i16))
                .collect(),
            message,
        }
    }

    /// Send the state of screens and windows. `request_id` 0 means that no one asked for it.
    pub(super) fn publish_workspace(&mut self, to: SocketAddr, request_id: u32) {
        /// The protocol's limit for a workspace payload.
        const MAX_JSON: usize = 60_000;
        let Some(pool) = self.pool.as_deref() else {
            return;
        };
        let json = pool
            .workspace_info(request_id, false, self.opts.fps)
            .to_string();
        let oversized = json.len() > MAX_JSON;
        if oversized && !self.status_oversized {
            tracing::warn!(
                bytes = json.len(),
                "Workspace status is too large to send; the headset keeps its last one"
            );
        }
        self.status_oversized = oversized;
        if !oversized {
            send(&self.socket, &ControlPacket::Workspace { json }, to);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::core::MonitorRect;
    use serde_json::json;

    fn sources() -> Vec<Source> {
        ["eDP-1", "Virtual-1-1"]
            .iter()
            .enumerate()
            .map(|(i, name)| {
                let rect = MonitorRect {
                    index: i as u8,
                    x: i as i32 * 800,
                    y: 0,
                    width: 800,
                    height: 600,
                };
                (name.to_string(), rect)
            })
            .collect()
    }

    fn parse(value: Value) -> Option<(u8, usize, u16, u16)> {
        DisplayCommand::parse(&value, &sources()).map(|c| (c.action, c.index, c.width, c.height))
    }

    #[test]
    fn commands_name_an_output_only_when_they_change_one() {
        let named = |action, name: &str| json!({"requestId":1,"action":action,"name":name,"width":800,"height":600});
        assert_eq!(parse(named(1, "")), Some((1, 0, 800, 600)));
        assert_eq!(parse(named(2, "Virtual-1-1")), Some((2, 1, 800, 600)));
        assert_eq!(parse(named(3, "gone")), None);
        assert_eq!(parse(named(8, "")), None);
        assert_eq!(parse(json!({"action":1,"width":800,"height":600})), None);
    }

    #[test]
    fn moves_keep_signed_positions_and_arrangements_carry_their_rows() {
        let moved = json!({"requestId":1,"action":4,"name":"eDP-1","width":-5,"height":7});
        assert_eq!(parse(moved), Some((4, 0, (-5i16) as u16, 7)));
        let negative_size = json!({"requestId":1,"action":3,"name":"eDP-1","width":-5,"height":7});
        assert_eq!(parse(negative_size), None);
        let rows = json!([{"name":"eDP-1","x":0,"y":0}]);
        let arrange = json!({"requestId":1,"action":5,"positions":rows});
        let command = DisplayCommand::parse(&arrange, &sources()).unwrap();
        assert_eq!((command.width, command.height), (0, 0));
        assert_eq!(command.positions, rows);
    }
}
