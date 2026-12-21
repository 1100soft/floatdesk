# Floatdesk

An X11-first host that places logical monitors in an Android XR workspace. In existing-desktop mode, active outputs form one H.264 stream and one XR screen, following the X11 arrangement. The host composites the cursor into the video and schedules frames when the pointer moves, even on an otherwise static desktop. All monitors share one workspace coordinate space.

This tree is the LAN proof of concept: RandR 1.5 regions, MIT-SHM capture, XDamage, XFixes, GStreamer H.264, and RTP/UDP. It is not encrypted. Keep it on a trusted network. The session boundary (`DisplayBackend`, `CaptureBackend`, `CursorBackend`, `EncodeBackend`) is where Wayland, Windows, macOS, and a WebRTC transport plug in later.

## Host

Run `floatdesk tray` (requires PySide6), or install a desktop launcher with `python3 scripts/install-tray.py`. The tray offers service controls, output status, logs and first-time backend setup. Status polling pauses while hidden; visible Qt helpers run without IBus input contexts. The server observes screen changes through a persistent native RandR connection.

Use **Settings → Workspace** in the headset to add, resize or remove independent desktop screens from a pre-provisioned VKMS pool. A pre-provisioned pool supports this without a reboot or privileged commands during use. Drag screen rectangles in Workspace to arrange them with snapping. Workspace lists actual modes and accepts custom dimensions without a product count/resolution limit; host metadata supplies an advisory resource estimate. External layout changes reload automatically. See [first-time setup](docs/virtual-display-setup.md).

Requires an X11 session (`DISPLAY`) and GStreamer with an H.264 encoder (`x264enc` is the portable fallback; `vah264enc`, `vaapih264enc`, and `nvh264enc` are used automatically when present).

```bash
cargo build --release
./target/release/floatdesk doctor
./target/release/floatdesk trial
./target/release/floatdesk serve --monitors 2 --width 1920 --height 1080
```

`doctor` only reads the server. `trial` creates one 1280×720 logical monitor named `Floatdesk-1`, checks that RandR lists it, and restores the framebuffer. `serve` enlarges the X screen, adds `Floatdesk-N` monitors with no physical output, and waits for a client hello on UDP `47000`.

`--existing` captures the bounding rectangle of active XRandR outputs, preserving their relative placement in one XR screen. It leaves their modes unchanged until you explicitly add or resize a Floatdesk-managed screen. It also works for a loopback test:

```bash
./target/release/floatdesk recv --host 127.0.0.1:47000 --output /tmp/floatdesk.h264 --seconds 5 &
./target/release/floatdesk serve --existing --duration 4 --encoder x264enc --fps 15
```

For long-running headset use, run the existing-desktop host under your user service manager instead of leaving a background process attached to a terminal or coding tool:

```bash
cargo build --release
./scripts/serve-existing.sh --encoder vah264enc --fps 60
journalctl --user -u floatdesk-live -f
```

`scripts/serve-existing.sh` installs a persistent graphical-session user unit through `scripts/manage-host.py`. It imports the current `DISPLAY` and `XAUTHORITY`, starts `floatdesk-live`, and does not stop an already running host. The unit restarts the host after a crash, logs to the journal, and is tied to the graphical session so it comes back after logout and reboot. Stop it with `systemctl --user stop floatdesk-live`. To change launch arguments, stop it and rerun the script. `FLOATDESK_BIN` can select a different executable.

On a cold start, the headset centers the desktop and moves the saved arrangement with it. Under **Settings → Connection**, save the computer’s Wake-on-LAN adapter MAC address to have Floatdesk send a magic packet when it starts. This requires Wake-on-LAN to be enabled on the computer and a local network that forwards the broadcast to that adapter.

Ctrl-C restores a virtual framebuffer. If the process is killed first, the saved size is in `$XDG_STATE_HOME/floatdesk/x11-screen.json` (or `~/.local/state/floatdesk/`). Put it back with:

```bash
floatdesk restore
```

`capture-once` writes a PPM of the top-left corner through MIT-SHM. `encode-once` writes an Annex-B file from a synthetic frame.

## Android XR client

The Jetpack XR app discovers the computer on the LAN and streams the combined desktop. Open the app and wait for the host connection. Install the APK with the Android SDK when developing locally.

```bash
cd client/android-xr
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Workspace and layout

Face an open palm toward yourself to show the control panel centered 0.40 metres ahead. Touch its buttons with the other hand, or look at a button until it highlights and pinch the palm hand's thumb and middle finger. Eye focus requires Android's eye-tracking permission. Use **Edit** on either palm menu to customize its buttons and labels.

- **Follow** toggles persistent head follow. Holding a deliberate fist briefly also activates follow.
- **Reset desktop** returns the authored arrangement to view and clears temporary focus. Placements are relative to the workspace origin and use the full orientation of the wearer's head when re-seated. The same arrangement works while reclining or lying sideways.
- **Layout** exposes the origin, corner resize handles, object movement, Align, Snap, Face, Auto adjust, Undo, Redo and saved layout slots. Pinch two points on one object for free manipulation. Select **Done** to resume ordinary input.
- **Reset support objects** restores support positions and sizes. **Settings → Viewing distance** sets the nearest and farthest depth layers (0.90 m and 1.2 m by default).
- The spherical projection switch changes between flat and curved presentation. Curved content follows a viewer-centered sphere while retaining the streaming resolution.

The headset's **Settings → Workspace** screen manages the host outputs. Drag screen rectangles to arrange them, and drop a virtual screen in the Trash to remove it. Closing Workspace restores the desktop and magnifiers.

### Desktop input and focus

**Hand mouse** works on the main desktop, magnifiers and other supporting video panes. **Tap to focus** and **Drag to move** work on the desktop reference. Both are enabled by default. **Hands off** temporarily suspends those three interactions and retains their settings.

- Thumb-to-index pinch clicks on release. Repeat for multiple clicks. Move while pinching or hold briefly to start a drag, then release to drop.
- Thumb-to-middle pinch with index open right-clicks on release. Move that hand while pinching to scroll. The default scroll direction is reversed and adjustable under **Settings → Pinches**.
- Pinch thumb, index and middle together for middle-click. Linux middle-click commonly pastes the primary selection.
- **Settings → Pinch thresholds** saves separate index and middle contact distances for each hand. Distances describe tracked joint positions. Smaller values require firmer contact.
- A stationary index pinch on the reference focuses a window, and middle selects a screen. The selected region fits inside the authored desktop footprint and central view. Moving an index pinch drags a window. The window toolbar also provides Focus and snap-grid choices.
- With a physical mouse, the cyan indicator identifies the current cursor owner across connected surfaces.

For persistent hand rays, choose **Settings → Input → Aiming method → Use hand aiming only** in Android XR. Hand tracking depends on the headset's sensors. Known gesture limitations are recorded in [gesture issues](docs/gesture-issues.md).

### Magnifiers and streaming

**Gaze to magnify** and **Aim to magnify** select windows after a short dwell. The palm **Magnifier** switch shows or hides saved magnifier panes. The pane menu adds or removes a magnifier and pins its window. Explicit X11 companion windows, menus and dialogs appear with their owner. A newly selected magnified window is raised once so clicks reach the visible content. The focus and magnification settings include a typing quiet period.

Streaming settings provide encoder effort, bitrate, sharpening and diagnostics. Window-based detail patches preserve source-native detail where needed. The diagnostics HUD reports host and headset CPU and memory, thermal severity, stream FPS and bitrate, image/redraw rates and sample ratios. The **Live resources** switch controls resource display. CPU usage is summed across cores (200% means two busy cores).

When Android reports severe thermal throttling, Floatdesk slows geometry updates. Critical or hotter status pauses video while keeping controls accessible. Video resumes after cooling.

## Development and verification

```text
crates/protocol    Control datagrams, RTP and workspace math
crates/host        X11 capture, GStreamer encoder and session
client/android-xr  Jetpack XR receiver
scripts           Host setup, verification and diagnostics
```

The [XR regression requirements](docs/xr-regression-requirements.md) define current behavior. The [architect handoff](docs/architect-handoff.md) describes subsystem ownership, and [historical notes](docs/history/README.md) record past implementations and experiments.

Run `python3 scripts/verify.py` for sequential Rust, Python and JVM checks. Use `--group integration` for host/private-X checks and `--group android` for the APK build and lint. See [the Android checks README](client/android-xr/checks/README.md) for headset verification and coverage limits.

On the development host, `python3 scripts/headset-matrix.py --soak-since "1 hour ago"` summarizes minute resource and frame-counter samples from the persistent XR log. The same script accepts `--soak-log` with a saved capture. The headset matrix and [crash-route inventory](docs/xr-crash-routes.md) document native crash evidence and device-only checks.
