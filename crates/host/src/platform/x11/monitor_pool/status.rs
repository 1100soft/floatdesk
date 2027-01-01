//! What the client is told about screens, windows and what this computer can handle.

use super::outputs::{output_role, query, virtual_name};
use super::{desktop_limits, power, MonitorPool};
use crate::platform::x11::windows::{
    observed_active_window, observed_catalogue, observed_system_catalogue,
};
use serde_json::{json, Value};
use std::collections::BTreeSet;

/// Text shown with the recommended desktop size.
const ESTIMATE: &str = "Rough planning estimate: available memory / 128 bytes per desktop pixel and 1 megapixel per CPU thread at 60 FPS. Advisory only; GPU, content and network can dominate.";
const BYTES_PER_PIXEL: u64 = 128;
const PIXELS_PER_THREAD_AND_SECOND: u64 = 1_000_000 * 60;

/// Memory available to programs, in bytes, or 0 if unknown.
fn available_memory() -> u64 {
    std::fs::read_to_string("/proc/meminfo")
        .unwrap_or_default()
        .lines()
        .find(|line| line.starts_with("MemAvailable:"))
        .and_then(|line| line.split_whitespace().nth(1))
        .and_then(|kibibytes| kibibytes.parse::<u64>().ok())
        .unwrap_or(0)
        * 1024
}

impl MonitorPool {
    /// The status message for the client. Field names are part of the protocol.
    pub fn workspace_info(&self, request_id: u32, busy: bool, fps: u32) -> Value {
        let outputs = query().unwrap_or_default();
        let screens: Vec<_> = outputs
            .iter()
            .filter_map(|output| {
                let (x, y, width, height) = output.geometry?;
                let modes: BTreeSet<_> = output
                    .modes
                    .iter()
                    .filter(|mode| mode.hz.is_finite() && mode.hz > 0.0)
                    .map(|mode| (mode.width, mode.height))
                    .collect();
                Some(json!({
                    "name": output.name,
                    "x": x,
                    "y": y,
                    "width": width,
                    "height": height,
                    "refreshHz": output.current_rate,
                    "managed": virtual_name(&output.name),
                    "primary": output.primary,
                    "role": output_role(&output.name),
                    "modes": modes,
                }))
            })
            .collect();
        let virtuals = || outputs.iter().filter(|o| virtual_name(&o.name));
        let modes: BTreeSet<_> = virtuals()
            .flat_map(|output| &output.modes)
            .filter(|mode| mode.hz > 0.0)
            .map(|mode| (mode.width, mode.height))
            .collect();
        let memory = available_memory();
        let threads = std::thread::available_parallelism().map_or(1, |n| n.get());
        let recommended = if memory > 0 {
            let by_cpu = threads as u64 * PIXELS_PER_THREAD_AND_SECOND / u64::from(fps.max(1));
            (memory / BYTES_PER_PIXEL).min(by_cpu)
        } else {
            0
        };
        let (window_focus, windows) = observed_catalogue();
        json!({
            "type": "status",
            "virtualScreensDisabled": power::disabled(),
            "requestId": request_id,
            "busy": busy,
            "screens": screens,
            "windows": windows,
            "systemWindows": observed_system_catalogue(),
            // Not in `windows` if it is a panel or the desktop. Null while nothing has the focus.
            "activeWindow": observed_active_window(),
            // The client checks these three abilities separately. All need the window catalogue.
            "windowFocus": window_focus,
            "gazeFocus": window_focus,
            "windowMagnify": window_focus,
            "available": virtuals().filter(|o| o.geometry.is_none()).count(),
            "modes": modes,
            "availableMemoryBytes": memory,
            "cpuThreads": threads,
            "recommendedPixels": recommended,
            "targetFps": fps,
            "estimate": ESTIMATE,
            "desktopLimits": desktop_limits(),
            "setupRequired": virtuals().next().is_none(),
        })
    }
}
