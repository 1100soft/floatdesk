# Floatdesk

Floatdesk shows a Linux X11 desktop in an Android XR headset (Samsung Galaxy XR). The screens keep their arrangement and
appear as one flat or curved desktop that you place in space. Single windows can be magnified next to it, and you control
everything with your hands, your gaze or the ordinary mouse.

The stream is not encrypted. Use it only on a trusted local network.

- Using it: [Host](#host), [Android XR client](#android-xr-client), [virtual screens](docs/virtual-display-setup.md)
- Working on the code: [Architecture](docs/architecture.md), [behavior requirements](docs/xr-regression-requirements.md),
  [open issues](docs/open-issues.md), [crash routes](docs/xr-crash-routes.md),
  [client checks](client/android-xr/checks/README.md)

## Host

The host needs an X11 session and GStreamer with an H.264 encoder. `vah264enc`, `vaapih264enc` and `nvh264enc` are used when
they are available, and `x264enc` is the fallback.

Scrolling and mouse clicks from the headset use virtual input devices. They need `libevdev` and write access to
`/dev/uinput`. If the desktop has no access to it, clicks can be off. `floatdesk doctor` shows this under "Mouse buttons".

```bash
cargo build --release
./target/release/floatdesk doctor     # checks the X server and the encoders, changes nothing
./scripts/serve-existing.sh --fps 60  # installs and starts the host as a user service
journalctl --user -u floatdesk-live -f
```

`serve-existing.sh` streams the screens you already have. The service restarts after a crash and starts again with the
graphical session. The script never stops a running host. To change the options, stop the service with
`systemctl --user stop floatdesk-live` and run the script again with all the options you want. Without options it keeps the
installed ones. Set `FLOATDESK_BIN` to use another executable.

`floatdesk tray` (needs PySide6) opens a tray icon with service controls, logs and display setup.
`python3 scripts/install-tray.py` adds it to the application menu.

### Virtual screens

With a prepared pool of virtual outputs, **Settings → Workspace** in the headset can add, resize and remove screens without
a reboot or administrator rights. Preparing the pool is a [one-time setup](docs/virtual-display-setup.md).

### Other commands

| Command | Purpose |
| --- | --- |
| `floatdesk serve --existing` | Run the host in the terminal. `--help` lists the options. |
| `floatdesk serve --monitors 2 --width 1920 --height 1080` | Enlarge the X screen and stream logical monitors that exist only there. Ctrl-C restores it. |
| `floatdesk restore` | Restore the X screen if that host was killed |
| `floatdesk trial` | Create one logical monitor, check it and restore the screen |
| `floatdesk recv --output /tmp/floatdesk.h264` | Receive the stream without a headset and write it to a file |
| `floatdesk capture-once`, `encode-once` | Test the capture or the encoder alone |

### USB cable

With the headset attached by USB, Floatdesk streams over the cable and returns to Wi-Fi when you unplug it. It needs USB
debugging on the headset, permission for this computer, and a running adb server (`adb start-server`). The host does the
rest. The cable also works without any network.

### Desktop sound

The headset plays what the computer plays to its default output. This needs PipeWire or PulseAudio and the GStreamer
elements `pulsesrc` and `opusenc`. The computer's speakers keep playing. Turn it off under **Settings → Streaming**.

## Android XR client

The app finds the computer on the local network by itself. Build and install it with the Android SDK:

```bash
cd client/android-xr
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Under **Settings → Connection** you can save the MAC address of the computer's network adapter. Floatdesk then wakes the
computer when it starts. Wake-on-LAN must be enabled on the computer.

### Workspace and layout

Face an open palm toward yourself to show the control panel centered 0.40 metres ahead. Touch its buttons with the other hand, or look at a button until it highlights and pinch the palm hand's thumb and middle finger. Eye focus requires Android's eye-tracking permission. Use **Edit** on either palm menu to customize its buttons and labels.

- **Follow** toggles persistent head follow. Holding a deliberate fist briefly also activates follow.
- **Reset desktop** returns the authored arrangement to view and clears temporary focus. Placements are relative to the workspace origin and use the full orientation of the wearer's head when re-seated. The same arrangement works while reclining or lying sideways.
- **Layout** exposes the origin, corner resize handles, object movement, Align, Snap, Face, Auto adjust, Undo, Redo and saved layout slots. Pinch two points on one object for free manipulation. Select **Done** to resume ordinary input.
- **Reset support objects** restores support positions and sizes. **Settings → Viewing distance** sets the nearest and farthest depth layers (0.90 m and 1.2 m by default).
- The spherical projection switch changes between flat and curved presentation. Curved content follows a viewer-centered sphere while retaining the streaming resolution.

The headset's **Settings → Workspace** screen manages the host outputs. Drag screen rectangles to arrange them, and drop a virtual screen in the Trash to remove it. Closing Workspace restores the desktop and magnifiers.

### Desktop input and focus

**Hand mouse** works on the main desktop, magnifiers and other supporting video panes. **Tap to focus** and **Drag to move** work on the desktop reference. Both are enabled by default. **Hands off** temporarily suspends those three interactions, and pan and zoom, and retains their settings.

- Thumb-to-index pinch clicks on release. Repeat for multiple clicks. Move while pinching or hold briefly to start a drag, then release to drop.
- Thumb-to-middle pinch with index open right-clicks on release. Move that hand while pinching to scroll. The default scroll direction is reversed and adjustable under **Settings → Pinches**.
- Pinch thumb, index and middle together for middle-click. Linux middle-click commonly pastes the primary selection.
- **Settings → Pinches** saves separate index, middle and ring contact distances for each hand. Distances describe tracked joint positions. Smaller values require firmer contact.
- A ring finger pinch on the desktop drags and zooms the view at the same time, with **Hand mouse** on or off: pull the hand closer to enlarge, push it away to shrink. A quick ring pinch returns to the normal view. These changes are temporary.
- With **Hand mouse** off, an index pinch on the desktop drags the view. A middle pinch zooms: pull the hand closer to enlarge, push it away to shrink. A quick middle pinch returns to the normal view. **Settings → Pan & zoom** chooses what the ring and index fingers do, and sets speeds and directions.
- Pinches that aim far from where you look are ignored, and the palm menu opens only when you look near your palm. **Aim to magnify** and the window menu marks respond only to a hand that aims near where you look. The mouse cursor stays in place while the hand aims elsewhere. Adjust this under **Settings → Gaze check**.
- A stationary index pinch on the reference focuses a window, and middle selects a screen. The selected region fits inside the authored desktop footprint and central view. Moving an index pinch drags a window. The window toolbar also provides Focus and snap-grid choices.
- With a physical mouse, the cyan indicator identifies the current cursor owner across connected surfaces.

For persistent hand rays, choose **Settings → Input → Aiming method → Use hand aiming only** in Android XR. Hand tracking depends on the headset's sensors. Known gesture limitations are listed in [open issues](docs/open-issues.md#input).

### Magnifiers and streaming

**Gaze to magnify** and **Aim to magnify** select windows after a short dwell. The palm **Magnifier** switch shows or hides saved magnifier panes. The pane menu adds or removes a magnifier and pins its window. Explicit X11 companion windows, menus and dialogs appear with their owner. A newly selected magnified window is raised once so clicks reach the visible content. The focus and magnification settings include a typing quiet period.

Streaming settings provide desktop sound, encoder effort, bitrate, sharpening and diagnostics. Window-based detail patches preserve source-native detail where needed. The diagnostics HUD reports host and headset CPU and memory, thermal severity, stream FPS and bitrate, image/redraw rates and sample ratios. The **Live resources** switch controls resource display. CPU usage is summed across cores (200% means two busy cores).

When Android reports severe thermal throttling, Floatdesk slows geometry updates. Critical or hotter status pauses video while keeping controls accessible. Video resumes after cooling.

## Development

Read the [architecture guide](docs/architecture.md) first. It has the repository map, the main flows and a table of where
to change things.

```bash
python3 scripts/verify.py                      # Rust, Python and JVM checks
python3 scripts/verify.py --group android      # debug APK and lint
python3 scripts/verify.py --group integration  # release host against private X servers
```
