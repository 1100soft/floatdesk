//! What only KWin's scripting interface can do.

use crate::error::{Error, Result};
use crate::platform::x11::X11Link;
use std::ffi::OsStr;
use std::io::Write;
use std::os::unix::fs::OpenOptionsExt;
use std::path::PathBuf;
use std::process::Command;
use std::sync::atomic::{AtomicU64, Ordering};
use x11rb::protocol::xproto::AtomEnum;

/// Whether the running window manager is KWin.
pub(super) fn is_running(link: &X11Link) -> Result<bool> {
    let check = link.atom(b"_NET_SUPPORTING_WM_CHECK")?;
    let Some(manager) = link.first_value(link.root, check, AtomEnum::WINDOW)? else {
        return Ok(false);
    };
    let (name, utf8) = (link.atom(b"_NET_WM_NAME")?, link.atom(b"UTF8_STRING")?);
    Ok(link.text(manager, name, utf8, 32)?.starts_with(b"KWin"))
}

/// Take a window out of quick tiling. KWin ignores geometry requests for a tiled window.
pub(super) fn clear_tile(window: u32) -> Result<()> {
    run_script(&format!(
        "const w = workspace.getClient({window}); if (w && w.tile) {{ w.tile = null; }}"
    ))
}

/// Load a script, run it once and unload it again. KWin reads scripts from a file only. Blocks
/// for up to a second per call if KWin does not answer.
pub(super) fn run_script(source: &str) -> Result<()> {
    static NEXT: AtomicU64 = AtomicU64::new(0);
    let plugin = format!(
        "floatdesk-geometry-{}-{}",
        std::process::id(),
        NEXT.fetch_add(1, Ordering::Relaxed)
    );
    let directory = std::env::var_os("XDG_RUNTIME_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(std::env::temp_dir);
    let path = directory.join(format!("{plugin}.js"));
    let mut file = std::fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .mode(0o600)
        .open(&path)?;
    let result = (|| {
        file.write_all(source.as_bytes())?;
        let output = call(
            "/Scripting",
            "org.kde.kwin.Scripting.loadScript",
            &[path.as_os_str(), plugin.as_ref()],
        )?;
        // The reply looks like "(3,)".
        let id = output
            .trim()
            .trim_start_matches('(')
            .split(',')
            .next()
            .and_then(|v| v.parse::<u32>().ok())
            .ok_or_else(|| Error::Msg("KWin did not load the placement script".into()))?;
        // The object path differs between KWin versions.
        let run = "org.kde.kwin.Script.run";
        let result = call(&format!("/Scripting/Script{id}"), run, &[])
            .or_else(|_| call(&format!("/{id}"), run, &[]));
        let _ = call(
            "/Scripting",
            "org.kde.kwin.Scripting.unloadScript",
            &[plugin.as_ref()],
        );
        result.map(|_| ())
    })();
    let _ = std::fs::remove_file(path);
    result
}

/// Call a D-Bus method of KWin and return the printed reply.
fn call(object: &str, method: &str, args: &[&OsStr]) -> Result<String> {
    let output = Command::new("gdbus")
        .args(["call", "--session", "--timeout=1"])
        .args(["--dest", "org.kde.KWin", "--object-path", object])
        .args(["--method", method])
        .args(args)
        .output()?;
    if !output.status.success() {
        return Err(Error::Msg(
            String::from_utf8_lossy(&output.stderr).trim().to_owned(),
        ));
    }
    Ok(String::from_utf8_lossy(&output.stdout).into_owned())
}
