//! Watches for display changes made outside Floatdesk.
use super::shared::Shared;
use super::transport::send_reload;
use super::Source;
use crate::platform::x11::{monitor_pool::MonitorPool, monitor_watch::MonitorWatch};
use std::net::UdpSocket;
use std::sync::mpsc::{sync_channel, Receiver, SyncSender};
use std::sync::Arc;
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

/// An arrangement that two consecutive observations agreed on.
pub(super) struct TopologyChange {
    /// When the confirming observation started.
    pub observed: Instant,
    pub sources: Vec<Source>,
}

/// Watch from `initial` until the session stops. Without it the thread ends immediately.
pub(super) fn watch(
    shared: Arc<Shared>,
    socket: UdpSocket,
    initial: Option<Vec<Source>>,
) -> (JoinHandle<()>, Receiver<TopologyChange>) {
    let (changes, receiver) = sync_channel(1);
    let thread = thread::spawn(move || {
        if let Some(initial) = initial {
            watch_loop(&shared, &socket, initial, &changes);
        }
    });
    (thread, receiver)
}

/// Report changes of the screens that were made outside Floatdesk. A change counts once two
/// observations in a row agree, because a change passes through intermediate states.
fn watch_loop(
    shared: &Shared,
    socket: &UdpSocket,
    initial: Vec<Source>,
    changes: &SyncSender<TopologyChange>,
) {
    let observer = MonitorPool::observer();
    let mut native = match MonitorWatch::open(&initial) {
        Ok(watch) => {
            tracing::info!("Watching display changes through native RandR events");
            Some(watch)
        }
        Err(error) => {
            tracing::warn!(%error,"Native display watch unavailable; using cached-state CLI fallback");
            None
        }
    };
    // The CLI fallback starts a process for every observation, so it polls less often.
    let naps = if native.is_some() { 2 } else { 8 };
    let mut published = initial;
    let mut previous = published.clone();
    // The client was told that a change is pending.
    let mut announced = false;
    let mut failing = false;
    while !shared.stopping() {
        let observed = Instant::now();
        let sources = match native.as_mut() {
            Some(watch) => watch.sources(),
            None => observer.sources(),
        };
        match sources {
            Ok(next) => {
                failing = false;
                if next != published && !announced {
                    send_reload(shared, socket, true);
                    announced = true;
                }
                if next == published && announced {
                    send_reload(shared, socket, false);
                    announced = false;
                }
                if next == previous && next != published {
                    let change = TopologyChange {
                        observed,
                        sources: next.clone(),
                    };
                    if changes.try_send(change).is_ok() {
                        published = next.clone();
                        announced = false;
                    }
                }
                previous = next;
            }
            Err(error) => {
                if !failing {
                    tracing::warn!(%error,"Could not read the display arrangement");
                }
                failing = true;
            }
        }
        for _ in 0..naps {
            if shared.stopping() {
                return;
            }
            thread::sleep(Duration::from_millis(75));
        }
    }
}
