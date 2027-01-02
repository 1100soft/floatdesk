# Architecture

Floatdesk shows a Linux X11 desktop in an Android XR headset. A Rust host captures the screens and single windows,
encodes them and sends them over the local network or a USB cable. A Kotlin app decodes them, draws them on surfaces in space, and sends
hand, gaze and pointer input back.

This guide explains how the code is organized and why. [Behavior requirements](xr-regression-requirements.md) say what
the wearer expects, [crash routes](xr-crash-routes.md) cover native lifetime, and [open issues](open-issues.md) list what
is broken or unverified.

- [Repository map](#repository-map)
- [How it runs](#how-it-runs)
- [Client packages](#client-packages)
- [Host modules](#host-modules)
- [Network protocol](#network-protocol)
- [Coordinate spaces](#coordinate-spaces)
- [State and persistence](#state-and-persistence)
- [Design decisions](#design-decisions)
- [Where to change things](#where-to-change-things)
- [Testing](#testing)
- [Debugging](#debugging)
- [Conventions](#conventions)

## Repository map

```text
crates/protocol/          Wire format shared by host and client: control packets, RTP, bitrate split
crates/host/              The `floatdesk` binary
  src/main.rs             Command line
  src/session.rs, session/  Client session: control loop, desktop stream, window streams, sound, cursor, USB relay
  src/platform/x11/       Capture, window catalogue and grouping, outputs, cursor, typing activity
  src/platform/touchpad.rs, virtual_mouse.rs, uinput.rs  Virtual touchpad for scrolling and virtual mouse (uinput)
  src/platform/adb.rs     Ports published on headsets that are attached by USB
  src/media/              GStreamer encoders for video and sound, and the mask for gaps between screens
  src/core/               Traits between the session and the platform
client/android-xr/
  app/src/main/java/dev/floatdesk/client/   The app, one package per responsibility
  checks/                 JVM checks and headset smoke tests
  tools/                  Generator for the checked-in guide models
scripts/                  Host service, tray, display setup, verification, crash and headset tools
docs/                     This guide, requirements, open issues, crash routes; history/ is archive only
```

## How it runs

### Startup

1. `floatdesk serve --existing` opens the X11 display, reads the active outputs, binds the control socket and starts the
   stream, cursor, topology and window-capture threads (`session/control.rs`).
2. `MainActivity` creates the `WorkspaceStore` and shows `FloatdeskApp` in `WorkspaceRuntime.kt`. `DeskConnection.start`
   opens the sockets. The manifest allows one activity only, because a stopped one keeps its sockets and scene. If the
   headset sleeps, `MainActivity` ends its task instead, because Android XR never gives such an activity its scene.
3. The host broadcasts a beacon. The client answers with a hello, and the host replies with its monitors and a session ID.
4. The client waits for stable tracking, places the saved layout in front of the wearer and presents the first frame.

The control loop runs on its own thread and may still be busy when the wearer disconnects. It makes every change in a
step of `ControlLoopOwnership`. `disconnect` ends the ownership first, which waits for a running step and refuses later
ones, so a late hello cannot reopen ports or decoders and a quick restart has one loop. `VideoSockets` opens the video
ports all or none.

`DeskConnection` keeps the sockets, epochs, control loop and desktop decoders, and is the only class of this package that
the rest of the app calls. It delegates to one class for each other task: `FocusRequests`, `WindowActionRequests`,
`DisplayRequests`, `TypingActivity`, `CursorMapPublisher`, `HostCursorImages`, `HostDiscovery`, `UsbRelay`,
`AudioPlayer` in `media`, and `NativeSubmissionGate` in `surface`.
`HostCommands` and `HostTelemetry` hold the JSON.

### Video

```text
X11 damage → capture.rs → encoder (GStreamer) → RTP packets, paced      host
  → reorder and reassemble → MediaCodec → VideoCompositor (EGL)         client
  → SceneCore surface with a flat or curved mesh
```

The whole arrangement of screens is one stream. Magnifiers and panels use a second path: the client opens a TCP
connection per captured window, asks for each frame, and gets it with metadata that describes the owner's and the
children's rectangles in that frame. `WindowCapturePool` shares one capture and one decoder between every pane that shows
the same window. The desktop can also use a window capture as a sharper patch.

A window frame shows the window pixel for pixel, up to a whole screen of 2560 by 1600. H.264 needs whole blocks of 16
pixels, so the host pads the frame and says in its header how much of it is content. It never scales a window to a coded
size that is a pixel smaller: that averages neighboring rows of text over the whole window. A frame that is not made of
whole blocks is cropped by the decoder, and Android then stretches it by two pixels, with the same effect. The patch is
read with a cubic filter, because the correction for a curved desktop moves its pixels by fractions.

Menus lie in the frame of the window or menu that they belong to, and can need more room than it has. Then the host
scales everything into the frame at first, so that a menu appears at once. After 250 ms it enlarges the frame, with a
quarter to spare when the encoding limits allow (`session/window/room.rs`). That restarts the encoder and replaces the
client's decoder and compositor, which takes about half a second with the last picture on the pane. A shell popup on a
sheet starts with room for submenus (`WindowCaptureFormat.menuSize`), and a running encoder keeps its size when menus close.
The host starts a new connection at the prepared size when it can, avoiding another compositor replacement on reconnect.

`MonitorDecoder.kt` receives and queues the desktop stream, and `DesktopCodec.kt` owns its codec. A codec that throws or cannot accept input for 500 ms is
released and replaced after a delay of 0.5 to 5 s, starting at a new keyframe. A window stream ends on the first error
instead, and the panes that show it decide when to try again. For the desktop patch `PatchRestart.kt` does so, with the
same delays. Every patch gets an input surface of its own in `WindowDetailLayer.kt`. A surface accepts one producer at a
time, so with a shared one the next window stayed without its patch while the stream before it was still ending.

The compositor draws crops, cutouts, the cursor marker, outlines and typing ink into the video. Several producers may ask
for a redraw, and one frame is drawn per display refresh.

### Sound

```text
monitor of the default output → Opus, 20 ms packets → RTP                                    host
  → AudioJitterBuffer (order, reserve, replacement) → OpusDecoder → AudioTrack               client
```

Sound shares no thread, socket or failure with the video. The client asks for it by naming a port in its hello, which it
repeats every second, and names none while the setting is off or the app is not in use. The host captures only while a
client wants sound. `AudioPlayer.kt` lets the headset's audio clock set the pace: it decodes the next packet when less than
40 ms are left to play. `AudioJitterBuffer.kt` keeps 80 ms in all and has no Android types.

### USB cable

```text
session ↔ UDP on 127.47.x.y ↔ session/usb.rs ↔ TCP through adb ↔ UsbRelay.kt ↔ UDP on 127.0.0.1 ↔ app
```

The host asks the adb server to publish its control port and its window port on each attached headset that has the app
(`platform/adb.rs`). A relay on each side carries the ordinary datagrams over that one TCP connection. For the host, the
headset is a client at a local address. For the app, the host is one more address that sends beacons, and
`HostDiscovery.kt` prefers it. Window streams are TCP and connect through adb directly.

Moving between Wi-Fi and the cable is the same as moving between two network interfaces: a new hello, a new client on
the host, released input and a keyframe. A cable takes over after 1.5 s of steady beacons, and the session leaves it as
soon as the connection ends.

### Input

The frame loop in `WorkspaceFrameLoop.kt` runs about every 10 ms, and every 50 ms during a cooling pause:

1. Read head, eyes and hands. Stop here while tracking is unreliable.
2. Find what each hand and the gaze point at, using the surfaces that are really presented.
3. Decide who owns the contact: palm menu, toolbar, layout edit, window drag, focus or Hand Mouse.
4. Recognize the gesture and send it. `PointerDispatch` merges moves and keeps every press and release.

Pinch samples are collected separately (`WorkspacePinchCapture`), so a quick pinch between two ticks is not lost. If
the root is missing, its scale is unusable, or an SDK coordinate conversion fails, the runtime discards the frame and
its buffered pinch samples, cancels held gesture ownership and releases host input. `GestureFrameConversion.kt`
isolates conversion exceptions and propagates cancellation. `PointerDispatch` retains the last queued drag point so a
release can still be sent when the current presentation has no host mapping. The host moves the real cursor through
`platform/x11/pointer.rs` and keeps its logical position in `session/cursor_map.rs`.

### Sleep and wake

`WorkspaceSession.kt` watches the device, the activity and the XR session separately, because they resume in any order.
On wake it requests Full Space, keeps the attached scene, reacquires tracking, seats the origin again and asks for a
keyframe. The scene is rebuilt only if its root was detached.

## Client packages

All under `dev.floatdesk.client`.

| Package | Responsibility | Start reading at |
| --- | --- | --- |
| (root) | Activity, session and wake, and the [runtime](#runtime) that wires everything together | `WorkspaceRuntime.kt` |
| `workspace` | The saved model: layout records, seat, reset, depth layers, JSON | `WorkspaceModel.kt`, `WorkspacePlacement.kt` |
| `geometry` | Pure math: vectors and poses, curved meshes, clipping, hit tests | `MonitorMesh.kt`, `MonitorRayHit.kt`, `MeshBlocks.kt`, `VideoGeometry.kt`, `VectorMath.kt` |
| `surface` | Lifetime of native surfaces, colliders and models; the registry of presented surfaces | `NativeVideoSurface.kt`, `TouchLayerPool.kt`, `SubmittedSurfaces.kt` |
| `desktop` | The main desktop: flat and curved surface, resize handles, focus framing, pan and zoom, overlay ink ([desktop](#desktop)) | `DesktopScene.kt`, `MonitorWarp.kt` |
| `pane` | Magnifiers, the desktop reference, companion windows, panels and popups ([panes](#panes)) | `WindowMagnifierPanel.kt` |
| `media` | RTP reassembly, decoding, the compositor, sound | `VideoCompositor.kt`, `AudioPlayer.kt` |
| `net` | Connection, protocol, USB relay, window captures, outgoing input, resource samples | `DeskConnection.kt`, `Protocol.kt` |
| `tracking` | Head, eye and hand handles, tracking quality, recovery | `WorkspaceTrackingPlacement.kt` |
| `input` | Pinch recognition, gaze, Hand Mouse, pan and zoom gestures, window dragging, aiming beams | `WorkspaceGestureDispatch.kt` |
| `manipulation` | Moving and resizing objects and the origin, guides | `TwoHandState.kt`, `GrabGuideRenderer.kt`, `GrabOutlines.kt` |
| `layout` | Layout commands: align, snap, face, auto adjust, reset support, history | `WorkspaceLayoutCommands.kt`, `LayoutAdjustment.kt`, `SupportSeats.kt`, `NewMagnifier.kt` |
| `cursor` | The 2D map the mouse moves in, and publishing it to the host | `WorkspaceCursorMap.kt`, `CursorProjection.kt`, `WorkspaceCursorPublication.kt` |
| `toolbar` | The menu above a window and the snap grid | `WorkspaceToolbarInteraction.kt` |
| `palm` | The palm menu and its editor | `WorkspacePalmInteraction.kt` |
| `settings` | Settings, screen arrangement and connection status panels | `WorkspaceSettingsPanel.kt` |
| `diagnostics` | The diagnostics overlay | `DiagnosticsOverlay.kt` |

`geometry` and the model in `workspace` are the bottom layer and contain no Android types. The runtime is the only
place that knows every package. A `Workspace*` class owns one job of the runtime, and the runtime passes it state and
callbacks.

### Runtime

`FloatdeskApp` in `WorkspaceRuntime.kt` creates the state, registers the effects and composes the scene.

| File | Owns |
| --- | --- |
| `WorkspaceRuntimeState.kt` | All remembered state, grouped into panes, input, follow, palm and focus requests, and the edits that several parts share, such as Reset desktop |
| `WorkspaceRuntimeEffects.kt` | Connection and stream settings, permissions, focus replies, guide models, screen changes |
| `WorkspaceFrameLoop.kt` | The order of one frame, pause and resume, and the release of held input on a dropped frame |
| `WorkspaceFrameTracking.kt` | Head, eyes and hands in desk space, and seating the origin |
| `WorkspaceFramePointers.kt` | What hands and gaze point at, whether they agree, window selection, contacts on the desktop reference |
| `WorkspaceFrameOverlays.kt` | Ink in the video, two-hand guides, aiming beams |
| `WorkspaceFrameFollow.kt` | When the layout follows the head: latched, by a fist, or after a seat until the head rests; and the lock between them |
| `WorkspaceFrameView.kt` | Panning and zooming the first desktop with the held view gesture, and restoring it |
| `WorkspacePalmActions.kt` | What each palm button does, and the saved palm layouts |
| `WorkspaceRuntimePanes.kt` | Composition of magnifiers, the reference, panels, companions and the toolbar |

Three rules keep this working:

- Effects and the frame loop outlive recomposition. They read `WorkspaceRuntimeState` at each use and never keep a value
  taken from a composition.
- The composables in these files have no restart scope of their own. They pass on values that are not Compose state, such
  as the latest viewer pose, and only a recomposition of `FloatdeskApp` refreshes those.
- The steps of a frame run in a fixed order without suspending. Later steps read what earlier ones wrote.

`WorkspaceStore.viewerReference` is the last reliable head pose. It is never saved. Reset desktop falls back to it, focus
framing uses it, and `monitorPlaced` keeps the desktop's viewing distance with it.

### Panes

A magnifier, the desktop reference, a companion, a panel, a popup and the drag preview are all one `WindowMagnifierPanel`
with its own native surface. The `Workspace*Panes.kt` files decide which panes exist and where they are. On the curved
desktop, menus do not get a pane each. They share a [popup sheet](#menus-share-one-surface).

| File | Owns |
| --- | --- |
| `WindowMagnifierPanel.kt` | The effects of a pane, and the order of one run: ticket, canvas, surface, input, producer, frames |
| `PaneRequest.kt` | What a run was started with, and separately the values that follow the composition |
| `PaneFit.kt` | Whether a pane keeps its depth, and whether the existing canvas can stay |
| `PaneCanvas.kt` | The native canvas, the retained canvas of a curved pane, and the first frame |
| `PanePresentationLease.kt` | The shared ticket for replacing a surface |
| `PaneSurface.kt` | Creating the surface, its first placement and its collider |
| `PaneInputListener.kt` | Native pointer events: hover, grab contacts, the one-hand move |
| `PanePresentation.kt` | The producer, its first frame, publishing submitted geometry, and the frame loop |
| `PanePreparation.kt` | Creating a popup sheet before there is a menu to show on it |
| `WorkspaceFixedMagnifiers.kt`, `MagnifierSlots.kt` | The magnifiers, and the places that keep their surfaces |
| `WorkspaceWindowSelection.kt`, `WindowMagnification.kt`, `FocusedWindow.kt` | Which window is magnified: the dwell of gaze and aim, and following the focus of the host |
| `PopupSheetPane.kt`, `PopupSheetContent.kt` | The composition of a popup sheet, publishing its menus, its touch layer |
| `WorkspaceMagnifierMenus.kt`, `PanelPopupSheet.kt` | Which menus are on the sheet of a magnifier, and on the one of the panels |
| `PaneFrame.kt`, `PaneGrab.kt`, `PaneInk.kt` | One frame: placement and scale, hands that hold the pane, and what is drawn over the image |

The calculations have no Android types. `MagnifiedWindow.kt` describes a pane with its units and spaces,
`MagnifierGeometry.kt` builds its mesh, `PaneClearance.kt` holds the depth rules, `PaneHitMapping.kt` converts between
rays, pane and image, `SavedPanePlacement.kt` converts saved panes, `CompanionPaneGeometry.kt` places children, and
`MagnifierDrag.kt` moves panes. `ShellPanelPlacement.kt` finds the panel or popup that a popup opened from, places it
there, and holds it back until it has settled. The host names that parent (`transient_for` in `shell.rs`).
`StandardCanvas.kt` has the size of the canvases that several panes use and decides whether a magnifier fits on one.
`PopupSheet.kt` lays out a sheet and its menus, and `PopupSheetState.kt` keeps its area and passes contacts on to the menu
under them. `PaneKeys.kt` is the only place that builds or reads a pane key.

A run is cancelled and started again when one of the effect's keys changes. The surface and its input listener survive
that, so the listener keeps the request that created it.

### Desktop

`DeskContent` in `DesktopScene.kt` composes the desktops of the active layout and the panels of the workspace itself:
diagnostics, Settings, status messages and the palm menu. Its parts are not restartable, so they recompose together.
Compose owns the flat surface of a desktop, and everything else follows it once per frame.

| File | Owns |
| --- | --- |
| `DesktopMonitor.kt` | One desktop: what is remembered, its effects, and creating and releasing its surface |
| `DesktopFrameLoop.kt` | One frame: resolution, shape, one-hand drag, corner handles, output, publishing submitted geometry |
| `DesktopInputPolicy.kt` | Native events in layout mode: handing them to the two-hand grab, starting a one-hand drag |
| `DesktopScope.kt` | What all desktops share, and the state that the loop, the input and the surface callbacks share |
| `DesktopSurfaceTicket.kt` | The turn to create the curved canvas, from the first shape to the first frame |
| `VideoOutputRequest.kt` | The pixel size of the video: how long a desktop stays at full size, and repeating a request that was lost |
| `DesktopCutouts.kt` | The holes in a curved desktop under the panes in front |
| `MonitorWarp.kt` | The flat and the curved native surface; `CurveFocus.kt`, `DesktopVideoShape.kt` and `MonitorInputListener.kt` belong to it |
| `ViewFraming.kt` | The math of pan and zoom: which image point is in the middle of the view, size limits, the preview |
| `CanvasFit.kt` | Where the present curve stands in for the next one during a pan |
| `CanvasPreview.kt` | What the canvas shows during a zoom, and until the mesh of the new size is accepted |
| `FrozenMonitor.kt` | The still image that is shown during a two-hand grab: a model for each grab, created through the gate and destroyed in two steps |

Pan and zoom produce the same placement as Focus: the home orientation, with another image point in the middle of the
view. `unfocusedDesktop` keeps the authored placement, and nothing is saved. Repeated mesh uploads are a
[crash route](xr-crash-routes.md). They also flicker during a pan: each needs a new pose too, and SceneCore sends pose and
mesh along separate paths. So both gestures make a mesh only on release. Until then a pan turns the present curve around
the eye to stand in for the right one, and a zoom scales the live surface. The cutouts move with the image meanwhile. One
curve can stand in for a slide of about 57°. A longer pan across an enlarged desktop makes a new one there.
A pinch that pans and zooms at once uses the zoom preview for both. After such a long slide it places the desktop at the
size it has reached and takes hold of it again.

A grab with both hands is the same for desktops and panes. `TwoHandManipulation.kt` owns it, `TwoHandState.kt` decides
when it starts and ends, and `GrabPlacement.kt` is the math of the held surface. `GrabTracking.kt` carries the hands of
the current frame. It stays a plain class without Compose state or submitted surfaces.

### Workspace, input and tracking helpers

The workspace package keeps authored state in `WorkspaceModel.kt`. `DeskLayout.kt` reconciles monitor
arrangements, `WorkspaceEdits.kt` applies edits, and `LayoutRecords.kt` and `LayoutSnapshot.kt` represent
origin-relative records and history snapshots. `WorkspaceStore.kt` owns persistence, using `WorkspaceJson.kt`,
`LayoutRecordJson.kt` and `WorkspaceMigration.kt` for encoding, decoding and migration.

- `ViewLayers.kt` owns viewing distances, diopter spacing, desktop depth and redistribution over a changed range.
  `OriginTransforms.kt` converts poses, seats, levels or recovers the origin, and rebases supporting records.
  `RoomPlacement.kt` converts the origin to the room and decides whether the layout may return to its place there.
  `WorkspacePlacement.kt` fits, focuses, restores and validates the desktop framing.
- `PinchPolicy.kt` provides shared contact thresholds. `PinchFrameBuffer.kt` preserves sampled edges across UI
  ticks, and `MouseGestures.kt` processes contacts, blocked input, held gestures, scroll and release in order.
  `WorkspacePinchCapture.kt` collects samples and `WorkspaceGestureDispatch.kt` dispatches their results.
  `HandRays.kt` keeps the latest native ray of each hand, which the listeners of desktops and panes write.
- `WindowInteraction.kt` owns host-pixel snapping and work areas, `WindowGrabController.kt` owns the
  held-window selection and drop state, and `WindowDragRay.kt` projects and bounds the drag contact.
  `FocusInteraction.kt` recognizes focus gestures.
- `ViewGestures.kt` recognizes the pinches that pan and zoom, and `ViewGestureSettings.kt` holds their settings.
  `WorkspaceFile.viewFingers` says which fingers may, and `PinchPolicy.kt` when a ring finger near the thumb is a pinch.
  `GazeCheck.kt` decides for them and for Hand Mouse whether a pinch aims near enough to the gaze to start, for the free
  mouse cursor, Aim to magnify and the menu marks whether a hand does, and for the palm menu and the fist whether the
  wearer looks near that hand.
  `palm/PalmOpening.kt` decides when the menu has to ask.
- `FistGesture.kt` reads the shape of a fist and decides when one is held.
- `WorkspaceInputGate.kt` arbitrates access to gesture paths. `WorkspaceAimRays.kt`, `HandMouseAim.kt`,
  `PointerControl.kt`, `WorkspacePointerRouting.kt` and `MouseDragBeam.kt` resolve and display pointer contacts.
  `HandMouseAim.kt` aims by the native ray before, during and after a pinch. A drag moves the pressed point by the
  movement of the ray on the held surface, so nothing jumps when the pinch starts. `surfaceRayFlat` in
  `geometry/SurfaceHit.kt` continues a surface past its edges for that. `ClickPause.kt` keeps the point still after a
  click. `MouseGestures.kt` presses the next click there at once, because the host measures from press to press.
  `GazeStabilizer.kt` filters gaze and `PanelGazeInput.kt` handles gaze on panels.
- `WorkspaceHeadTracking.kt`, `WorkspaceEyeTracking.kt` and `WorkspaceHandTracking.kt` acquire SDK tracking.
  `HandJointSnapshot.kt` samples joints, `HandPoses.kt` derives controls, and `HandTrackingQuality.kt` filters
  unreliable samples. `EyeTrackingLifecycle.kt` owns eye acquisition policy.
  `TrackingGuard.kt` and `GestureFrameConversion.kt` guard tracked frames, and
  `WorkspaceTrackingPlacement.kt` updates the live tracking placement and remembers its place in the room.
  `HeadSettling.kt` tells when the head rests after a start or a wake.

### Settings and diagnostics helpers

`MonitorManagerPanel.kt` owns page navigation and the fixed header and scroll container. Its settings pages live
in `FocusMagnificationSettings.kt`, `ViewingDistanceSettings.kt`, `StreamingSettings.kt`, `PinchSettings.kt`,
`PanZoomSettings.kt`, `GazeCheckSettings.kt` and `ConnectionSettings.kt`. `SettingControls.kt` has the headings, switches,
choices and sliders that the gesture pages share. `WorkspaceSettingsPanel.kt` owns display management, with
`ScreenArrangementEditor.kt` presenting the arrangement and `ScreenArrangement.kt` handling its geometry.
`ViewStatusPanel.kt` presents connection and view status.

`DiagnosticsOverlay.kt` composes the foreground patches and samples telemetry.
`DiagnosticsGeometry.kt` describes their placement, `HudGlyphTexture.kt` owns the retained bitmap and draws
its mesh and topology, and `DiagnosticsCanvas.kt` draws the text and screen map into a canvas. The Java smoke
entry points use these same rendering types.

## Host modules

| Module | Responsibility |
| --- | --- |
| `session.rs`, `session/control.rs` | Start, the control loop that owns the socket, input devices and displays, and shutdown |
| `session/shared.rs` | State shared with the workers, the current client and the lock order |
| `session/datagrams.rs`, `pointer.rs` | Binary packets: hello, goodbye, pointer, touchpad, resends |
| `session/messages.rs` | JSON messages, and the replies kept for retried requests |
| `session/display.rs`, `topology.rs` | Display changes by the client and by others, and the stream restart after them |
| `session/streaming.rs`, `transport.rs` | Desktop stream: capture, encode, packetize, pace; outgoing control packets and the beacon |
| `session/window.rs`, `window/stream.rs`, `window/atlas.rs`, `window/room.rs` | Window streams over TCP: connections and framing; capture with children composed into the owner's frame; the size of a frame and its padding; when a frame grows for menus |
| `session/cursor.rs`, `cursor_map.rs` | Cursor image, and the logical map that decides where the real cursor goes |
| `session/audio.rs` | Sound for a client that asked for it: capture, packets, retry |
| `session/usb.rs` | The relay that stands in for a headset on a cable, and when its ports are published |
| `session/receiver.rs` | Test receiver behind `floatdesk recv` |
| `platform/x11/link.rs`, `layout_notice.rs` | The X connection and its shared requests; telling Qt about a new layout |
| `platform/x11/pointer.rs`, `mouse.rs` | The only output of moves and buttons, for the hands and for the mirrored mouse; the lease of a held button |
| `platform/uinput.rs`, `touchpad.rs`, `virtual_mouse.rs` | Creating kernel input devices; the touchpad for scrolling; the mouse with absolute positions |
| `platform/x11/capture.rs` | Screen capture through shared memory, driven by damage events for the whole desktop |
| `capture/render_target.rs`, `atlas.rs`, `window.rs` | Scaling on the X server; several rectangles in one image; the backing pixmap of one window |
| `platform/x11/windows.rs` | The window row sent to the headset, and the entry points of `windows/` |
| `windows/catalogue.rs`, `shell.rs` | Application windows and which one has the focus; panels and Plasma surfaces, with the parent of each popup |
| `windows/grouping.rs`, `companions.rs` | Owners that applications do not name; the menus and dialogs shown with a window. With a panel or shell popup, only menus |
| `windows/bounds.rs`, `occluders.rs` | Rectangles with and without the frame; what covers a window |
| `windows/actions.rs`, `kwin.rs` | Focus, raise, move, resize and close; leaving KWin's quick tiling |
| `platform/x11/monitor_pool.rs`, `monitor_pool/change.rs` | Moves screens; adds, resizes and removes virtual ones through Plasma or XRandR |
| `monitor_pool/outputs.rs`, `plasma.rs`, `layout.rs` | What XRandR reports; `kscreen-doctor`; the rules for a connected arrangement |
| `monitor_pool/power.rs`, `status.rs` | Disabling and restoring all virtual screens; the status message for the client |
| `platform/x11/arrange.rs` | Moves all outputs in one RandR step |
| `platform/x11/monitor_watch.rs` | Notices layout changes made elsewhere |
| `platform/x11/typing.rs` | When and which keys were typed, for the quiet period and key labels |
| `platform/adb.rs` | Publishes ports on attached devices that have the app, through the running adb server |
| `media/encoder.rs`, `audio.rs`, `gst.rs` | Encoder choice; capture and encoding of sound; GStreamer loaded at run time |

GStreamer is loaded with `libloading`, so the host builds without its development files.

## Network protocol

Everything is unencrypted and meant for a trusted local network.

| Channel | Port | Content |
| --- | --- | --- |
| Control | UDP 47000 on the host | Packets with the magic `FDC1`, version 1, little-endian |
| Desktop video | UDP 48000 and up on the client | RTP, payload type 96 |
| Desktop sound | UDP 48010 on the client | RTP, payload type 111, one Opus packet of 20 ms each. Lost packets are not resent. |
| Window video | TCP, control port + 2 | One request and one framed reply per frame, checked against the session ID |
| USB relay | TCP, control port, only from this computer | The datagrams of all UDP channels, each with its length and its port on the headset (`tunnel.rs`) |

On the headset, adb publishes the relay as 127.0.0.1:47000 and window video as 127.0.0.1:47002, whatever port the host uses.

`crates/protocol/src/control.rs` and `net/Protocol.kt` implement the same packets, which `net/Packet.kt` describes. To add a field, append it after the
existing ones. Both decoders check the fields they know and ignore what follows. `MonitorStatus` extensions carry a tag,
and unknown tags are skipped. `Cursor` ends in pixel data and cannot be extended this way. `Workspace` packets carry JSON.
Add a case to `compatibility_tests` in `control.rs` and to `checks/monitor_management.py`.

Window video requests can carry `frameWidth` and `frameHeight` in coded pixels. The host validates the pair using
the capture sizing rules for the requested limits and padding. A valid pair supplies the client's prepared size on a
new connection and signals that the client can follow encoder growth. Missing or invalid dimensions preserve the older
sizing behavior.
`activeWindow` in the `Workspace` packet is the X11 ID of the focused window, also if no list has it. Without the field
the client follows no focus. The host sends the packet at once when it changes.

Rows in the `Workspace` packet's `systemWindows` list can carry `transient_for` with the X11 ID of a listed parent.
When the parent is absent, popup placement falls back to the panel under the cursor or the nearest panel.

## Coordinate spaces

Most placement bugs come from mixing these up.

| Space | Unit | Used for |
| --- | --- | --- |
| Host root pixels | px | Windows, outputs, the real cursor |
| Desktop UV | 0 to 1 | A point in the combined desktop image, or in one captured source |
| Presentation | 0 to 1 | The same image after visual spacing between screens is inserted (`ScreenPresentation`) |
| Surface-local | scene units | Contacts on a panel or mesh |
| Desk space | scene units | Everything in the scene, relative to the attached root. `unitsPerMeter` converts. |
| Origin frame | m, relative | What is saved. The layout's own axes and seat. |
| Cursor map | px | Upright rectangles of all surfaces around the desktop's pixels, seen from the saved seat, independent of head and gaze |

Conversions between SceneCore and the app's own types are in `surface/SceneConversions.kt`. A native hit is converted with
`hitInfo.transform * (rawHit / activityRootScale)`. The ray of an event only needs its lengths divided by
the same scale (`surfaceInputRay`). `ActivitySpace.transformPoseTo` would also turn it by the tilt of the root.

## State and persistence

`WorkspaceFile` is one immutable value with the settings and the layout. The runtime holds it as Compose state, replaces
it with a copy on each change, and saves it through `WorkspaceStore`.

| Where | File | Content |
| --- | --- | --- |
| Headset, app files | `workspace.json` | Settings, layout records and seat |
| | `layout-history.json`, `saved-layouts.json` | Undo history, and saved slots |
| | `room-origin.json` | Where the origin was in the room, and when. Used for five minutes, and may be lost. |
| | `wake-history.log`, `connection-events.log` | Bounded event logs |
| Host, `$XDG_STATE_HOME/floatdesk` | `x11-screen.json` | The screen size to restore after `serve --monitors` |
| | `virtual-screens.json` | The arrangement saved by "Disable virtual screens" |

Rules for saved data:

- A layout record holds a pose and a size relative to the origin. Depth is a fraction of the viewing-distance range.
- Only layout edits write records. The origin's place in the world, facing, focus framing, fitting and follow are computed
  and never part of the workspace, its history or a slot. The one exception is `room-origin.json`, which only a start or
  a wake reads, and only to leave the layout where it was. It holds room coordinates (perception space), because the
  activity's space gets a new origin at every start.
- `WorkspaceJson.kt` decodes settings and legacy placement fields. `WorkspaceMigration.kt` resolves schema 1 into
  origin coordinates and schema 2 from layout records, including the legacy first-screen origin when records are absent.
  A damaged monitor row is dropped, invalid numeric fields take their defaults, and damaged layout records recover
  individual fields from the corresponding saved poses. Snapshot decoding for undo and slots remains strict.
- `WorkspaceStore.kt` isolates history and slot damage from workspace loading. Invalid history entries are skipped and
  the selected index is remapped. A wholly unreadable workspace is copied to the first unused `workspace.v1.json`,
  `workspace.v1.1.json`, and so on before replacement. Unusable history and slot files are archived on read.
- Writes serialize first and use a temporary file and atomic rename. I/O and JSON errors are logged. A failed workspace
  write leaves its prior file intact, and a failed history append still preserves the authored workspace edit.
  The in-memory history and slots are updated after successful writes.
- Keep existing keys. The key `gaze_to_focus` belongs to the setting shown as Gaze to magnify.
  The live viewer reference and units are session-only.

## Design decisions

Each of these replaced something that failed on the headset. Do not reverse one without new evidence from the device and
the wearer's agreement.

### No gravity

The wearer may be lying down. Up, level and horizontal mean the origin's axes, or the head's for head-relative UI. A
world-up vector or a yaw-only rotation in placement code is a bug.

The origin itself is level when it faces the saved seat and is upright by the seat's axes. `levelOriginRotation` in
`OriginTransforms.kt` is the only rule for that, used by origin drags, Reset origin and Reset desktop. Drags used to add the
shortest turn to the previous rotation, and the frame rolled a little more with each one. The origin is not tied to the
desktop, which is an object like any other.

### Presented geometry is the truth

A surface publishes its pose, mesh, visible part and source mapping to `SubmittedSurfaces` after its producer has
presented. Hit tests, cutouts, cursor placement, companion windows and foreground fitting read that registry. Using the
intended geometry instead makes input and picture disagree while a surface is changing. A pane is withdrawn when its
picture disappears, not when its producer ends: a magnifier keeps its last picture through a pause of its stream, and while
it was withdrawn for that time, the mouse could not enter it (`PaneRequest.pictureStays`). The exceptions are layout previews,
the first request of a new surface, and direct decoding.

### Cutouts instead of depth sorting

Separate video surfaces are not sorted by depth reliably. The desktop mesh therefore gets a hole behind each pane in front
of it. Only a pane that has presented opaque content may cut a hole, otherwise the room shows through. Transient UI is
moved toward the viewer until it clears both the visible triangles and the whole native canvas of what is behind it, at
the same direction and apparent size.

### Fixed depth

Objects keep their radial layer. The order is desktop, magnifiers, panels and menus, diagnostics (`ViewLayers`), spaced in
diopters. Only the viewing-distance setting redistributes them.

Shell popups and the preview of a dragged window are the exception. They name the surfaces they must cover, and
`keepsAuthoredPaneDepth` lets those panes be fitted in front of them. Being `fixed` does not decide this, because every
pane is `fixed`. Use that function in each new fit or scale path.

### Native surfaces are reused and serialized

Creating or replacing surfaces is the main crash route. A curved pane keeps one canvas and moves a transparent opening
inside it. Panels and popups have separate slots, because a panel fills its canvas. Allocations wait for a shared
ticket, meshes go through one gate, and retired surfaces are never disposed. The full rules are in [crash
routes](xr-crash-routes.md#rules).

### The desktop is resized without a producer

While a sharper window is shown, the desktop's video texture has the full size of the host's desktop. Android XR loses
requests for another size when frames are being drawn into the surface: on 1 January 2027 only 11 of 18 took effect, and
binding the output again did not help. With the output released for 50 ms before the request, 33 of 33 did. Why is not
known. `DesktopFrameLoop.kt` therefore releases the output, waits, requests the size and binds the output again. It holds
the surface ticket from the release to the end (`DesktopSurfaceTicket.beginResize`), so that no other surface is
created in the middle of it. `VideoOutputRequest.kt` then compares the size that is drawn, because the call reports no
error.

### Menus share one surface

A menu is the surface that opens most often while the workspace is in use, and new surfaces are what the renderer
sometimes rejects. So on the curved desktop each magnifier has one transparent surface for all levels of its menus, and
the panels have one together: the popup sheet. It covers about 69° of the view. Preparation starts after the owner has
presented, and goes through the shared surface ticket before attaching the touch layer. The sheet stays hidden between
menus and retains its surface across capture changes.

- The capture of a window contains its menus, also for a popup of the shell. Every frame is drawn in parts (`VideoTile`),
  each menu where the desktop has it. All levels change in step. A deeper level reuses the same surface and keeps its
  placement when the existing sheet area still fits.
- `net/PopupSheetArea.kt` is the rectangle of the desktop that the sheet stands for. It is laid out around the first menu
  and kept while that menu is open, unless another one lies beyond its edge. The surface has 2560 pixels on each side,
  so that areas of up to 2508 pixels are not scaled down.
- The surface is made before its menus are known, and menus in front of a magnifier are often at a third of its distance.
  So the sheet is always scaled to the distance of its menus (`PaneFit.keepsCanvas`), although it keeps its depth like
  other fixed panes. Unscaled, it had a third of its pixels left, and menus were the harder to read the larger their
  window was.
- Each menu is published as a pane of its own with its usual key, and with the part of the sheet's mesh that it covers
  (`geometry/SphericalCrop.kt`). Aiming and the openings in the desktop do not know about sheets. For the mouse map a
  menu names the pane that it [continues](#one-map-for-the-mouse-and-the-layout-commands).
- The capture member records the area and menu bounds used to draw each frame. `PopupSheetContent` uses the presented
  frame to replace the surface owner's entire list in `SubmittedSurfaces` and to fit the touch layer over those menus.
  Contacts in an overlap go to the topmost menu. Gaps let aiming reach the panes below. Hiding the sheet withdraws all
  of its published panes.

Detached dialogs, a second chain of panel popups at the same time and the flat desktop use separate panes. So does a
submenu that the capture does not contain within 1.5 seconds, as with an older host.

### Magnifiers have places with surfaces of their own

There can be four magnifiers (`MaxMagnifiers` in `workspace/MagnifierCap.kt`). Each can show another window at full
resolution, and with two panels, a popup and the window patch that makes eight streams. The host allows twelve
(`MAX_CONNECTIONS` in `session/window.rs`), so that dialogs with a stream of their own still open.

On the curved desktop `MagnifierSlots` keeps a place for each of them, with a surface for the window and one for its menus.
They are created for the first magnifier in a place. A removed magnifier leaves them to the next one, and nobody changes
places. A saved layout with more magnifiers gets more places. It is shown completely, and only adding is refused.

Empty places create nothing ahead. They did for a few hours on 1 January 2027, and the renderer rejected
[nearly every start](xr-crash-routes.md#when-the-renderer-rejects).

- Every place has the standard canvas: 2560 pixels for 69° of view, like a popup sheet. A magnifier of any usual size is
  an opening in it, so resizing one creates no surface. Only one that is larger than the canvas gets another.
- The canvas may have been made for a magnifier at another distance, so it is scaled (`PaneCanvas.keptScale`). The
  scale is decided when a magnifier arrives or gets another size, and then stays. If it followed the head, every change
  of the window would bend the picture a little differently.
- On the flat desktop a magnifier fills a canvas of its own size.

A new magnifier is a copy of the one whose button was pressed (`layout/NewMagnifier.kt`). The copy is turned down around
the saved seat, in the axes of the original, until it is free of the others. It never uses the head pose: a head that leans
would tilt it.

### What runs in every frame is not built again

The frame loop runs up to a hundred times a second, on the thread that also submits everything, and its work is a large
part of the heat. So it compares before it builds:

- A pane that only moves keeps the meshes of its last frame (`retainedPaneFrame`).
- A ray is tested against blocks of a mesh first, and against the triangles of a block only if it passes through it
  (`MeshBlocks.kt`). The result is the same as with all triangles.
- Triangles of the desktop that lie on one screen with nothing in front of them are copied without clipping
  (`clippedVideoGeometry`).
- A native call is made only when its value changes (`NativeNodeState`, `MonitorWarp.show`).

The picture is never made coarser for this.

### Heat takes pictures per second before it takes the picture

`net/ThermalVideoGate.kt` turns the heat of the headset into one of three steps, once a second:

| Step | When | What changes |
| --- | --- | --- |
| Full | Ordinary use | Nothing |
| Eased | The sensor shows 79.5 °C, until it has been below 77.5 °C for 30 s. Also after every pause | 15 new pictures per second for the desktop and the windows instead of 30 |
| Paused | Android's level is critical, until it has been moderate for 2 s | No video |

Android's level alone is not enough for the eased step. On the Galaxy XR it is the same from 73 °C, which is ordinary use,
up to the pause at 80 °C, and `getThermalHeadroom` has no value there. So `net/HeatSensor.kt` reads the temperature from a
file of the kernel, which shows 1.1 to 1.5 °C more than the sensor behind the level. Where the file is missing, only a pause
leads to the eased step, for five minutes.

The rate is a wish to the host: `maxFps` in `renderState` for the desktop, and the `fps` in each request for a window. Neither
restarts an encoder. Tracking, gestures and the size and quality of the pictures stay the same in this step.
In one comparison of 2.5 minutes each, the headset was 1.9 °C cooler at 15 pictures per second than at about 22, with the
same fan speed. The load of the app hardly changes, because its frame loops do not depend on the pictures.

### Every native instance has a model of its own

A curved pane receives input through an invisible glTF model with a collider. `surface/CurvedMonitorInput.kt` shapes it, and
`surface/TouchLayerPool.kt` creates it. Each model is used for one instance only, because
[later instances of a model](xr-crash-routes.md#copies-of-a-loaded-model) are the ones the renderer has rejected. Models are
also never closed, since the renderer may still use their material. So the layer of a closed pane waits in the pool for the
next pane with the same grid. Loading another model takes about 0.1 seconds, and only happens when no layer is free.

`GrabGuideRenderer.kt` coordinates the outline, beams and origin marker. `manipulation/GrabOutlines.kt` owns the outline
entities and their loaded models. `tools/generate_grab_guides.py` produces `grab-outline.glb` with 24 edge nodes, two pinch
nodes and two contact nodes in that order. The `guide_renderer` check verifies the order and the outline lifecycle.

Each additional simultaneous outline loads its own copy of the asset. Entity creation uses the shared native submission
gate, and the outline stays hidden until the settle interval has passed and its nodes have been placed. Flat and curved
grabs reuse the same entities by updating node transforms. On teardown, the outline entities are disposed before their
models are released while the session is still alive.

### The renderer's command queue is emptied by the app

SceneCore runs a copy of the Filament renderer in this process, but another process draws. Nothing here empties the
copy's command queue in ordinary use. Every new desktop shape adds about 600 bytes to it, and past 6 MB the app dies.
`surface/RendererQueue.kt` calls the renderer's public `flushAndWait` every 2 seconds from the frame loop, between surface
transactions. SceneCore 1.0.0 offers no way to that object, so `surface/SceneCoreRenderer.kt` finds it by reflection. If a
newer SceneCore flushes by itself or offers a call, use that and remove `RendererQueue.kt`.

### The renderer is asked before each shape whether it still works

After the system's renderer rejects a change, the app's next shape [aborts the process](xr-crash-routes.md#aborts-that-report-an-older-failure).
`NativeSubmissionGate` therefore asks `surface/RendererCheck.kt` whenever a submission is due. After a rejection it
submits nothing more and the journal records the reason, the time and the last shapes. The picture stays frozen then,
because the connection cannot recover. The check reaches the system's extension library by reflection, starting at
`SceneCoreRenderer.kt`. For 1.5 seconds after each new native object it also asks in every frame, so that the journal
shows when a rejection came. It must stay optional: only an answer that differs from an earlier healthy one may hold
shapes back. These two uses are the only reflection in the client.

### Four identities

A layout slot or pane key, an X11 window ID, a captured region and a native surface have different lifetimes. Never use one
as another. A child pane's key includes its magnifier (`menu:<childId>:<magnifierKey>`), so two magnifiers can show the
same child.

### Windows are grouped only by explicit ownership

The X11 transient property decides. Each exception is one pure function in the host's window code with its own test. The
distance at which a child counts as detached is defined on both sides, as `FAR_CHILD_GAP` in the host and `FarChildGap` in
the client, and must be changed together. Chromium names its window as the parent of every submenu, so `attach_submenus`
puts a submenu that is far from the window with the menu beside it.

The bounds in a captured frame identify a window only by ID, position and size. Compare them with `sameBounds`, not with
`==`, which also compares what only a catalogue knows.

### A virtual mouse instead of XTest

XTest clicks can crash X servers before 26.1 that use the modesetting driver, and `WarpPointer` can set off the crash after
such a click ([crash history](history/crash-incidents-2026.md)). On an X server with a graphics driver, all moves and
buttons therefore come from one virtual mouse, also when the host mirrors the physical mouse. Do not add a warp or an XTest
button anywhere else.

- A call returns when the X server shows the effect. The cursor loop relies on this to tell its own moves from warps by
  others. It skips raw motion that comes from the virtual mouse.
- libinput holds back a release that follows its press within 25 ms. The next move waits for it, so it cannot carry the
  release to another place.
- Without `/dev/uinput`, buttons use XTest only where that is safe, and are off otherwise. `floatdesk doctor` tells which
  way applies. X servers without a graphics driver, such as Xvfb, keep warps and XTest.
- The tests of the virtual mouse in `pointer_device_tests.rs` click and can crash the server. Run them in a virtual
  machine only.

### One map for the mouse and the layout commands

`WorkspaceChart.kt` in `geometry` flattens the directions around the saved seat into the desktop's image. A direction on
the desktop gets exactly the pixel seen there. Beside it, equal steps of azimuth and elevation in the origin's axes are
equal steps in the map. A division by forward depth was used before. It stretched everything away from the center, and
its axes were those of the head at the last layout edit.

`surfaceFootprint` in `CursorProjection.kt` turns a surface into its rectangle on the chart. The cursor map, Snap, Auto
adjust and Reset support all use it, so what a command puts side by side is side by side for the mouse. Two choices in it
matter:

- Surfaces are taken as they curve for a wearer in the seat who looks at their center. The presented curve follows the
  gaze, and a map made from it would move with the eyes. It can therefore differ from the picture by a few degrees at the
  far edges of a wide desktop.
- A rectangle lies at the mean position of each edge. Edges bow in the map, and the outermost points made thin panels
  several times too wide.

The rectangles stay upright. The outline as it is seen only decides whether overlap marks are drawn.

Popups are brought forward along the line of sight from the head, often to a third of their owner's distance. Seen from
the seat they would then shift against their owner by several degrees, so that the mouse cannot follow what the eyes see.
`SubmittedPane.attached` is therefore the same picture at the owner's depth (`paneAtAttachedDepth`), and the map uses it.
Drawing and input use the real geometry.

A menu on a popup sheet extends the picture of the pane it opened from, `SubmittedPane.continues`. Its rectangle in the
map is that pane's, continued to the menu's pixels (`continuedBounds`), and not its own footprint. The edges of two
footprints bow differently, which moved a menu by up to 85 pixels against its window. There the cursor was drawn on the
window while the application already had it in the menu. The first popup of a panel keeps its own footprint, because it
may have been moved or made smaller to fit the view.

### The host owns the cursor

The headset publishes a 2D map of its surfaces, and the host decides where the cursor is in it. When a surface disappears
for a moment, a still cursor keeps its position.

### The cable is another address

If the senders of the session wrote into the USB connection themselves, a stalled cable would block the control loop, an
open cable would take the packets of a client on the network, and window streams would need a path of their own. The
relays keep the cable out of the session: no sender knows about it, a full cable drops datagrams like a full network, and
the client alone decides which way it uses. Do not add a check for USB to a send or receive path.

- The host talks to the running adb server and never starts one. A server that it started would belong to its service,
  and restarting the service would end every other use of adb.
- Devices that adb reaches over Wi-Fi are ignored. Only a host that listens on all addresses publishes ports, so the
  hosts of the checks leave the headset alone.
- Sound follows the headset's audio clock. Paced by the system clock it would drift until packets come too late. A new
  capture on the host has a new SSRC, from which the buffer knows that the sequence numbers start again.

### Host safeguards

- Never create or remove XInput master devices. It crashed the Plasma session.
- After an isolated change, one more frame is sent, because a decoder may hold the last one back.
- Outputs are identified by connector name. Virtual outputs run at their lowest refresh rate.

### Assumptions that were wrong

- "It builds and frames decode, so it works." Composition, depth, hit areas and input need the headset.
- "The pane reports ready, so its geometry is final." Ready, presented and cut out are three separate steps.
- "One fix covers a crash signature." The same abort came from several routes.
- "The journal will be there later." Logcat rotates. Collect the report soon after a crash.
- "A feature is missing." Eye Mouse, floating magnifiers, per-output streams and gaze-driven streaming quality were removed
  on purpose.

## Where to change things

| Task | Place |
| --- | --- |
| Add a setting | Field in `WorkspaceModel.kt`, key with a default in `WorkspaceJson.kt`, control in `settings/` |
| Add a palm menu button | `PalmAction` in `palm/`, its handling in `WorkspacePalmActions.kt` |
| Add a layout command | `layout/WorkspaceLayoutCommands.kt` |
| Change pinch recognition | `input/MouseGestures.kt`; distances are in `input/PinchPolicy.kt` |
| Change panning or zooming | `input/ViewGestures.kt` for the pinches, `desktop/ViewFraming.kt` for the movement |
| Change how far a pinch, an aiming hand, an open palm or a fist may be from the gaze | `input/GazeCheck.kt` |
| Change what counts as a fist, or how long it takes | `input/FistGesture.kt` |
| Change how a double click holds its point | `input/ClickPause.kt`; its time is in `input/MouseGestures.kt` |
| Change when the renderer's command queue is emptied | `surface/RendererQueue.kt` |
| Change what counts as a stopped renderer | `surface/RendererCheck.kt` |
| Change how touch layers are created or reused | `surface/TouchLayerPool.kt` |
| Change what a hand or gaze targets | `input/WorkspacePointerRouting.kt` |
| Change the curve or its input | `geometry/MonitorMesh.kt` for the shape, `MonitorRayHit.kt` for contacts, `InteractionPatches.kt` for the collider, `SphericalCrop.kt` for a part of it. Run the geometry, gesture and warp checks. |
| Change where a new magnifier appears | `layout/NewMagnifier.kt` |
| Change how many magnifiers there can be | `workspace/MagnifierCap.kt`, and the streams that the host allows in `session/window.rs` |
| Change how menus are laid out | `pane/PopupSheet.kt` on the curved desktop, `CompanionPaneGeometry.kt` and `ShellPanelPlacement.kt` for the first menu and for separate panes |
| Change what is drawn into the video | `desktop/WorkspaceVideoOverlays.kt` for the content, `media/VideoPass.kt`, `InkPass.kt` and `KeyLabelPass.kt` for the drawing |
| Change the depth order or distances | `ViewLayers` in `workspace/ViewLayers.kt` |
| Group another application's windows | A link function in the host's `platform/x11/windows/grouping.rs` and a test in `windows/tests.rs` |
| Add a control packet field | [Network protocol](#network-protocol) |
| Change how much sound is buffered | `media/AudioJitterBuffer.kt`, with the simulated speaker in `checks/audio_stream.py` |
| Change when the cable is used | `net/HostDiscovery.kt` |
| Support another encoder | `crates/host/src/media/encoder.rs` |
| Support another platform | Implement the traits in `crates/host/src/core/` |

## Testing

```sh
python3 scripts/verify.py                      # Rust, Python and JVM checks
python3 scripts/verify.py --group android      # debug APK and lint
python3 scripts/verify.py --group integration  # release host against private X servers
```

Each check writes a log, and the script prints where. The [checks README](../client/android-xr/checks/README.md) says what
each one covers and how to write one. Android builds need the normal Gradle cache (`GRADLE_USER_HOME=$HOME/.gradle`).

No check covers SceneCore, native hits, depth, wake or comfort. State clearly whether a change was seen on the headset.

## Debugging

| Question | Where to look |
| --- | --- |
| Host behavior | `journalctl --user -u floatdesk-live -f`. Set `RUST_LOG=debug` for more. |
| What X11 offers | `floatdesk doctor` |
| Client behavior | `adb logcat -s Floatdesk`. Add `FloatdeskNative` (surface journal), `FloatdeskWake`, `FloatdeskLayout`, `FloatdeskGrab`, `FloatdeskPinch`, `FloatdeskDrag` or `FloatdeskCursor`. Never clear logcat. |
| Native crash | `python3 scripts/xr-crash-report.py`, then [crash routes](xr-crash-routes.md#when-it-crashes) |
| Gray scene after wake | `adb shell run-as dev.floatdesk.client cat files/wake-history.log` |
| Lost connection | `connection-events.log` in the same directory |
| No USB connection | The host logs "headset can connect over USB". `adb reverse --list` must show ports 47000 and 47002. The client logs changes in `connection-events.log`. |
| No sound | The host logs "desktop audio started" or why it is unavailable. The client logs "Desktop audio interrupted". |
| Speed and heat | The diagnostics overlay, and `python3 scripts/headset-matrix.py --soak-since "1 hour ago"` |
| Stream without a headset | `floatdesk recv --host 127.0.0.1:47000 --output /tmp/out.h264` |

If `adb devices` is empty, restart the adb server before concluding that the headset is not connected. Details are in
`.cursor/rules/adb-headset.mdc`.

## Conventions

- Kotlin is formatted by `scripts/format-kotlin.py`, Rust by `cargo fmt`, Python by `ruff format`.
- A file is named after the main thing in it and starts with a comment that says what it is for.
- Comments explain constraints and reasons. They describe the code as it is, not its history.
- Names carry units where they matter: `timeoutMillis`, `distanceMeters`.
- Keep math and decisions in files without Android types, so that the checks can run them.
- Everything that touches the scene runs on the main thread. Decoding, networking and pinch sampling do not.
- A fixed bug gets a check for the rule that was broken. A changed behavior gets a changed requirement.
