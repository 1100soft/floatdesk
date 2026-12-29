//! One-Hz process telemetry. GPU values are per-process DRM engine counters, not system-wide guesses.
use super::shared::Shared;
use std::collections::HashMap;
use std::fs;
use std::sync::atomic::Ordering;
use std::time::Instant;

/// CPU time used by this process, in clock ticks, from `/proc/self/stat`.
fn cpu_ticks(text: &str) -> Option<u64> {
    // The process name in parentheses may contain spaces and parentheses.
    let (_, fields) = text.rsplit_once(") ")?;
    let fields: Vec<_> = fields.split_whitespace().collect();
    let user: u64 = fields.get(11)?.parse().ok()?;
    let system: u64 = fields.get(12)?.parse().ok()?;
    Some(user + system)
}

fn process_ticks() -> Option<u64> {
    cpu_ticks(&fs::read_to_string("/proc/self/stat").ok()?)
}

fn resident_mib() -> f64 {
    let pages = fs::read_to_string("/proc/self/statm")
        .ok()
        .and_then(|text| text.split_whitespace().nth(1)?.parse::<u64>().ok())
        .unwrap_or(0);
    let page_size = unsafe { libc::sysconf(libc::_SC_PAGESIZE) }.max(1);
    pages as f64 * page_size as f64 / 1_048_576.0
}

/// Memory of the whole computer that programs can still get.
fn available_mib() -> Option<f64> {
    let text = fs::read_to_string("/proc/meminfo").ok()?;
    let value = text
        .lines()
        .find_map(|line| line.strip_prefix("MemAvailable:"))?;
    let kib: u64 = value.split_whitespace().next()?.parse().ok()?;
    Some(kib as f64 / 1024.0)
}

/// Busy nanoseconds and engine capacity, by DRM client ID and engine name.
type GpuCounters = HashMap<(String, String), (u64, u64)>;

/// The counters of every GPU connection of this process. Drivers publish them with its open files.
fn gpu_counters() -> GpuCounters {
    let mut counters = HashMap::new();
    let Ok(files) = fs::read_dir("/proc/self/fdinfo") else {
        return counters;
    };
    for file in files.take(256).flatten() {
        let Ok(text) = fs::read_to_string(file.path()) else {
            continue;
        };
        let Some(id) = text
            .lines()
            .find_map(|l| l.strip_prefix("drm-client-id:").map(str::trim))
        else {
            continue;
        };
        for line in text.lines() {
            let Some((key, value)) = line.split_once(':') else {
                continue;
            };
            let Some(engine) = key.strip_prefix("drm-engine-") else {
                continue;
            };
            if engine.starts_with("capacity-") {
                continue;
            }
            let Some(ns) = value
                .split_whitespace()
                .next()
                .and_then(|v| v.parse::<u64>().ok())
            else {
                continue;
            };
            let capacity = text
                .lines()
                .find_map(|l| {
                    l.strip_prefix(&format!("drm-engine-capacity-{engine}:"))
                        .and_then(|v| v.trim().parse::<u64>().ok())
                })
                .unwrap_or(1)
                .max(1);
            counters.insert((id.to_owned(), engine.to_owned()), (ns, capacity));
        }
    }
    counters
}
/// Load of the busiest engine in percent. Connections that share an engine type are added up, and
/// one that opened after `before` counts from the next sample.
fn busiest_engine(before: &GpuCounters, now: &GpuCounters, elapsed: f64) -> Option<f64> {
    let mut engines: HashMap<&str, (u64, u64)> = HashMap::new();
    for (key, (busy, capacity)) in now {
        if let Some((earlier, _)) = before.get(key) {
            let (total, parallel) = engines.entry(&key.1).or_insert((0, *capacity));
            *total = total.saturating_add(busy.saturating_sub(*earlier));
            *parallel = (*parallel).max(*capacity);
        }
    }
    engines
        .values()
        .map(|(busy, capacity)| *busy as f64 / (elapsed * 1e9 * *capacity as f64) * 100.0)
        .map(|percent| percent.clamp(0.0, 100.0))
        .reduce(f64::max)
}

/// Counter values at the previous sample; each report covers the time since then.
pub(super) struct Sampler {
    at: Instant,
    ticks: u64,
    bytes: u64,
    frames: u64,
    gpu: GpuCounters,
}
impl Sampler {
    pub fn new() -> Self {
        Self {
            at: Instant::now(),
            ticks: process_ticks().unwrap_or(0),
            bytes: 0,
            frames: 0,
            gpu: gpu_counters(),
        }
    }

    /// The `resourceStats` message. A value that cannot be read is null.
    pub fn sample(&mut self, shared: &Shared) -> serde_json::Value {
        let elapsed = self.at.elapsed().as_secs_f64().max(0.001);
        let ticks = process_ticks().unwrap_or(self.ticks);
        let ticks_per_second = unsafe { libc::sysconf(libc::_SC_CLK_TCK) }.max(1) as f64;
        let gpu = gpu_counters();
        let bytes = shared.video.bytes.load(Ordering::Relaxed);
        let frames = shared.video.encoded.load(Ordering::Relaxed);
        let value = serde_json::json!({
            "type": "resourceStats",
            "cpuPct": ticks.saturating_sub(self.ticks) as f64 / ticks_per_second / elapsed * 100.0,
            "rssMiB": resident_mib(),
            "availableMiB": available_mib(),
            "gpuPct": busiest_engine(&self.gpu, &gpu, elapsed),
            "fps": frames.saturating_sub(self.frames) as f64 / elapsed,
            "mbps": bytes.saturating_sub(self.bytes) as f64 * 8.0 / elapsed / 1e6,
            // No longer measured. Clients expect the fields.
            "captureMs": null,
            "encodeMs": null,
            "quality": shared.encoder.quality.load(Ordering::Relaxed),
            "bitrate": shared.encoder.bitrate.load(Ordering::Relaxed),
        });
        *self = Self {
            at: Instant::now(),
            ticks,
            bytes,
            frames,
            gpu,
        };
        value
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn proc_name_can_contain_spaces_and_parentheses() {
        let text = "12 (encoder (worker)) S 1 2 3 4 5 6 7 8 9 10 21 34 0";
        assert_eq!(cpu_ticks(text), Some(55));
    }

    #[test]
    fn gpu_load_adds_connections_and_reports_the_busiest_engine() {
        let counters = |rows: &[(&str, &str, u64, u64)]| -> GpuCounters {
            rows.iter()
                .map(|(client, engine, busy, capacity)| {
                    ((client.to_string(), engine.to_string()), (*busy, *capacity))
                })
                .collect()
        };
        let before = counters(&[
            ("1", "video", 0, 2),
            ("2", "video", 100, 2),
            ("1", "render", 0, 1),
        ]);
        let now = counters(&[
            ("1", "video", 600_000_000, 2),
            ("2", "video", 600_000_100, 2),
            ("1", "render", 500_000_000, 1),
            ("3", "render", 900_000_000, 1),
        ]);
        let load = busiest_engine(&before, &now, 1.0).unwrap();
        assert!((load - 60.0).abs() < 1e-6, "{load}");
        assert_eq!(busiest_engine(&GpuCounters::new(), &now, 1.0), None);
    }
}
