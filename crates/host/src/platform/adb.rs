//! Makes ports of this computer reachable on Android devices that are attached by USB.
//!
//! This is `adb reverse`, asked of the adb server directly. Starting the `adb` program instead
//! would leave a server that belongs to this service, and stopping the service would then end every
//! other use of adb. Without a running server nothing is published.
//!
//! A request is its length as four hexadecimal digits and its text. The server answers `OKAY`, or
//! `FAIL` with a message in the same form as a request.
use crate::error::{Error, Result};
use std::collections::HashMap;
use std::io::{Read, Write};
use std::net::{Ipv4Addr, SocketAddr, TcpStream};
use std::time::{Duration, Instant};

const SERVER: SocketAddr = SocketAddr::new(std::net::IpAddr::V4(Ipv4Addr::LOCALHOST), 5037);
const TIMEOUT: Duration = Duration::from_secs(2);
/// How long a device is believed not to have the app.
const MISSING_APP: Duration = Duration::from_secs(60);

/// A port on the device, and the port of this computer that it leads to.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Mapping {
    pub device: u16,
    pub host: u16,
}

/// Publishes the same ports on every attached device that has one app installed. Other devices are
/// left alone, because every app on a device can use its published ports.
pub struct PortPublisher {
    server: SocketAddr,
    app: &'static str,
    mappings: Vec<Mapping>,
    /// Whether an attached device has the app, and when that was found out. An attachment gets a
    /// new number whenever the device or its adb daemon returns.
    apps: HashMap<String, (bool, Instant)>,
}

/// One attachment of a device to the adb server.
#[derive(Debug, PartialEq, Eq)]
struct Attachment {
    serial: String,
    /// The server's number for it, unique until the server restarts.
    id: String,
}

impl PortPublisher {
    pub fn new(app: &'static str, mappings: Vec<Mapping>) -> Self {
        Self {
            server: SERVER,
            app,
            mappings,
            apps: HashMap::new(),
        }
    }

    /// Publish the ports where they are missing, and return the serial numbers of the devices that
    /// did not have them. Repeat this, because a mapping ends with the device's connection.
    pub fn publish(&mut self) -> Result<Vec<String>> {
        let attached = usb_attachments(&self.ask(None, "host:devices-l")?.message()?);
        self.apps
            .retain(|id, _| attached.iter().any(|device| device.id == *id));
        let mut published = Vec::new();
        for device in attached {
            match self.publish_on(&device) {
                Ok(true) => published.push(device.serial),
                Ok(false) => {}
                // It may just have been unplugged, and the others still need their ports.
                Err(error) => tracing::debug!(device = device.serial, %error, "adb reverse"),
            }
        }
        Ok(published)
    }

    /// Returns whether a port was missing.
    fn publish_on(&mut self, device: &Attachment) -> Result<bool> {
        if !self.has_app(device)? {
            return Ok(false);
        }
        let existing = self.ask(Some(device), "reverse:list-forward")?.message()?;
        let missing: Vec<_> = self
            .mappings
            .iter()
            .filter(|mapping| !is_listed(&existing, **mapping))
            .collect();
        for Mapping { device: at, host } in &missing {
            let request = format!("reverse:forward:tcp:{at};tcp:{host}");
            // The first answer accepts the request, and the second one is its result.
            self.ask(Some(device), &request)?.status()?;
        }
        Ok(!missing.is_empty())
    }

    fn has_app(&mut self, device: &Attachment) -> Result<bool> {
        if let Some((found, at)) = self.apps.get(&device.id) {
            if *found || at.elapsed() < MISSING_APP {
                return Ok(*found);
            }
        }
        let request = format!("shell:pm path {}", self.app);
        let found = self
            .ask(Some(device), &request)?
            .rest()?
            .starts_with("package:");
        self.apps.insert(device.id.clone(), (found, Instant::now()));
        Ok(found)
    }

    /// Open a connection for one request, to the server itself or to a device.
    fn ask(&self, device: Option<&Attachment>, request: &str) -> Result<Answer> {
        let stream = TcpStream::connect_timeout(&self.server, TIMEOUT)?;
        stream.set_read_timeout(Some(TIMEOUT))?;
        stream.set_write_timeout(Some(TIMEOUT))?;
        let mut answer = Answer(stream);
        if let Some(device) = device {
            answer.request(&format!("host:transport-id:{}", device.id))?;
        }
        answer.request(request)?;
        Ok(answer)
    }
}

/// The connection of a request that the server has accepted.
struct Answer(TcpStream);
impl Answer {
    fn request(&mut self, text: &str) -> Result<()> {
        self.0
            .write_all(format!("{:04x}{text}", text.len()).as_bytes())?;
        self.status()
    }
    fn status(&mut self) -> Result<()> {
        let mut status = [0u8; 4];
        self.0.read_exact(&mut status)?;
        match &status {
            b"OKAY" => Ok(()),
            b"FAIL" => Err(Error::Msg(format!("adb: {}", self.message()?))),
            _ => Err(Error::Msg("adb: unexpected answer".into())),
        }
    }
    fn message(&mut self) -> Result<String> {
        let mut digits = [0u8; 4];
        self.0.read_exact(&mut digits)?;
        let length = std::str::from_utf8(&digits)
            .ok()
            .and_then(|digits| usize::from_str_radix(digits, 16).ok())
            .ok_or_else(|| Error::Msg("adb: unexpected answer".into()))?;
        let mut text = vec![0u8; length];
        self.0.read_exact(&mut text)?;
        Ok(String::from_utf8_lossy(&text).into_owned())
    }
    /// Everything until the device closes the connection.
    fn rest(&mut self) -> Result<String> {
        let mut text = Vec::new();
        self.0.read_to_end(&mut text)?;
        Ok(String::from_utf8_lossy(&text).into_owned())
    }
}

/// The usable devices of `devices-l` on a cable. A device that adb reaches over Wi-Fi has no `usb:`
/// field, and a detour over adb would only make Wi-Fi slower.
fn usb_attachments(listing: &str) -> Vec<Attachment> {
    listing
        .lines()
        .filter_map(|line| {
            let mut fields = line.split_whitespace();
            let serial = fields.next()?;
            if fields.next()? != "device" {
                return None;
            }
            let fields: Vec<_> = fields.collect();
            fields.iter().find(|field| field.starts_with("usb:"))?;
            let id = fields
                .iter()
                .find_map(|field| field.strip_prefix("transport_id:"))?;
            Some(Attachment {
                serial: serial.to_owned(),
                id: id.to_owned(),
            })
        })
        .collect()
}

/// Lines of the listing end in the port on the device and the one it leads to.
fn is_listed(listing: &str, mapping: Mapping) -> bool {
    let wanted = [
        format!("tcp:{}", mapping.device),
        format!("tcp:{}", mapping.host),
    ];
    listing
        .lines()
        .any(|line| line.split_whitespace().skip(1).eq(&wanted))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;
    use std::sync::{Arc, Mutex};
    use std::thread;

    const LISTING: &str = "\
CABLE    device usb:3-5.1 product:xrvst2ue model:SM_I610 device:xrvst2 transport_id:7
192.168.1.93:5555 device product:xrvst2ue model:SM_I610 device:xrvst2 transport_id:8
LOCKED   unauthorized usb:3-5.2 transport_id:9
PHONE    device usb:1-2 product:p model:m device:d transport_id:10
";

    #[test]
    fn only_authorized_devices_on_a_cable_are_used() {
        let ids: Vec<_> = usb_attachments(LISTING)
            .into_iter()
            .map(|device| device.id)
            .collect();
        assert_eq!(ids, ["7", "10"]);
    }

    #[test]
    fn a_mapping_to_another_port_does_not_count() {
        let mapping = Mapping {
            device: 47000,
            host: 47000,
        };
        assert!(is_listed("UsbFfs tcp:47000 tcp:47000\n", mapping));
        assert!(!is_listed("UsbFfs tcp:47000 tcp:5000\n", mapping));
        assert!(!is_listed("UsbFfs tcp:470001 tcp:47000\n", mapping));
        assert!(!is_listed("", mapping));
    }

    /// An adb server with the devices of [`LISTING`]. Only the first one has the app.
    fn fake_server(log: Arc<Mutex<Vec<String>>>, existing: &'static str) -> SocketAddr {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        thread::spawn(move || {
            for stream in listener.incoming() {
                let mut stream = stream.unwrap();
                let mut device = String::new();
                loop {
                    let mut size = [0u8; 4];
                    if stream.read_exact(&mut size).is_err() {
                        break;
                    }
                    let size = std::str::from_utf8(&size).unwrap();
                    let mut request = vec![0; usize::from_str_radix(size, 16).unwrap()];
                    stream.read_exact(&mut request).unwrap();
                    let request = String::from_utf8(request).unwrap();
                    log.lock().unwrap().push(format!("{device}>{request}"));
                    let block = |text: &str| format!("OKAY{:04x}{text}", text.len());
                    let answer = if let Some(id) = request.strip_prefix("host:transport-id:") {
                        device = id.to_owned();
                        stream.write_all(b"OKAY").unwrap();
                        continue;
                    } else if request == "host:devices-l" {
                        block(LISTING)
                    } else if request.starts_with("shell:") && device == "7" {
                        "OKAYpackage:/data/app/base.apk\n".into()
                    } else if request.starts_with("shell:") {
                        "OKAY".into()
                    } else if request == "reverse:list-forward" {
                        block(existing)
                    } else {
                        "OKAYOKAY".into()
                    };
                    stream.write_all(answer.as_bytes()).unwrap();
                    break;
                }
            }
        });
        address
    }

    fn publisher(existing: &'static str) -> (PortPublisher, Arc<Mutex<Vec<String>>>) {
        let log = Arc::new(Mutex::new(Vec::new()));
        let mappings = [(47000, 5000), (47002, 5002)]
            .map(|(device, host)| Mapping { device, host })
            .to_vec();
        let mut publisher = PortPublisher::new("app", mappings);
        publisher.server = fake_server(Arc::clone(&log), existing);
        (publisher, log)
    }

    #[test]
    fn ports_are_published_only_where_the_app_is_installed() {
        let (mut publisher, log) = publisher("UsbFfs tcp:47000 tcp:5000\n");
        assert_eq!(publisher.publish().unwrap(), ["CABLE"]);
        let requests = log.lock().unwrap().clone();
        let forwards: Vec<_> = requests
            .iter()
            .filter(|line| line.contains("reverse:forward"))
            .collect();
        assert_eq!(forwards, ["7>reverse:forward:tcp:47002;tcp:5002"]);
        // The second time the devices are not asked for the app again.
        publisher.publish().unwrap();
        let requests = log.lock().unwrap();
        let questions = requests.iter().filter(|line| line.contains("pm path"));
        assert_eq!(questions.count(), 2);
    }

    #[test]
    fn complete_mappings_are_left_alone_and_a_missing_server_is_an_error() {
        let (mut publisher, log) =
            publisher("UsbFfs tcp:47000 tcp:5000\nUsbFfs tcp:47002 tcp:5002\n");
        assert!(publisher.publish().unwrap().is_empty());
        let requests = log.lock().unwrap();
        assert!(!requests.iter().any(|line| line.contains("reverse:forward")));
        let unused = TcpListener::bind("127.0.0.1:0").unwrap();
        publisher.server = unused.local_addr().unwrap();
        drop(unused);
        assert!(publisher.publish().is_err());
    }
}
