# Client checks

The Android and Jetpack XR libraries do not run on a development computer. These checks compile the real production
files, unchanged, next to small stand-ins for the platform types they mention, and run the result on the JVM.

A pass says that the logic is right for the samples in the check. It says nothing about SceneCore rendering, depth,
native hit coordinates, joint accuracy, the system's hand rays, wake or thermal behavior. Those need the headset.

## Run

From the repository root:

```sh
python3 scripts/verify.py                                        # Rust, Python and all JVM checks
python3 scripts/verify.py --group jvm --only jvm-gestures        # one check; repeat --only for more
python3 client/android-xr/checks/gestures.py /path/to/gradle/lib # directly, with a Kotlin compiler directory
```

`verify.py` finds the Kotlin compiler in the Gradle cache. Build the client once first, or pass `--gradle-lib`.
The `workspace_store`, `decoder_recovery`, `capture_rebuild`, `window_frames` and `host_requests` checks require Android SDK Sources (the SDK directory from environment or local.properties),
using the actual Android JSON implementation compiled with javac after removing platform annotations.

## Write or change a check

`kotlin_harness.py` does the work. `production("A.kt", "B.kt")` returns whole production files, found by file name in
any package. `run_check` joins them with the check's substitutes and its `main`, compiles and runs them.

- Everything is joined into one file without packages, so app imports disappear and top-level names must be unique.
- Keep logic worth testing in files without Android types. Otherwise the check needs a substitute for each type.
- When you move a declaration to another file, add that file to every check that needs it.
- `fake_gl.py` has recording stand-ins for EGL, GL, `Handler` and `SurfaceTexture`, for checks that run the compositor.
- Never copy production code into a check. Test the file itself.

## JVM checks

| Area | Check | What it covers |
| --- | --- | --- |
| Input | `gestures` | Two-point manipulation, grab guides, palm alignment and touches, which palm opens the menu, spherical projection of contacts |
| | `mouse_gestures` | Click, double and triple click with a slow second pinch, right click, scroll and drag recognition, buffered pinch frames, gaze filtering, refusal by the gaze check, cancellation |
| | `view_gestures` | Pan, zoom and restore pinches; an index pinch that does both, and its preview; the ring pinch, and fists and other pinches that look like one; the gaze check; the fist that starts Follow, from the first frame of a hand and through misread ones; pans upright like Focus, the curve that stands in during a pan, zoom around the held point, size limits |
| | `focus_interaction` | Focus and window selection, magnifiers following the focus of the host, window snapping and grab/ray routing, Hand Mouse drags by the native ray and past the edges, the rest after a click, the free cursor only near the gaze, aim and gaze routing, popup settling, the chain that goes on the popup sheet, toolbar targets, pane inclusion, focus framing, overlay ink, live palm editor input gating, exclusion between Hand Mouse and the view gestures, also for a ring pinch, failed frame conversion and held-input release |
| | `panel_input` | Palm panel gaze activation and the eye tracking lifecycle |
| | `hand_quality`, `hand_snapshot` | Rejection of pose jumps and duplicate hands; which joints are read |
| | `surface_input`, `resize_beam` | Contacts on large curved colliders; aiming beams after a resize |
| Geometry | `dynamic_projection` | The curved mesh, its inverse, recovery from tracking gaps but not from pauses of the app, and the head that settles after a wake |
| | `workspace_chart` | Viewing directions to desktop pixels: exact on the desktop, continuous around it, independent of how the arrangement is turned; screen spacing and pane rectangles; menus that continue their window |
| | `new_magnifier` | A new magnifier is below its original with the same size and turn, free of the others, from any seat and origin; the first one is level below the desktop |
| | `curved_resize` | The resize frame around a curved screen |
| | `popup_sheet` | The surface that all levels of a menu share: place of each menu, touching edges, when its area is kept, all pixels on a canvas that was made for another distance, the parts of the picture and their sharpening, the touch layer and contacts |
| | `diagnostics_geometry` | Placement of the diagnostics overlay and screen spacing |
| | `frozen_frame` | The frozen image written as GLB |
| | `frozen_monitor` | The still image of a grab: its turn at the gate, a grab that ends while it loads, the image destroyed before its model, the end of the session |
| Native lifetime | `monitor_warp` | Flat and curved desktop surfaces, ownership and mode switches, zoom preview until the new mesh is accepted, uploads only after a pan or a very long slide, conversion of native rays |
| | `desktop_surface_ticket` | The turn of a desktop to create a canvas or to resize its video: held until the first frame or the end of the resize, returned after every outcome |
| | `magnifier_slots` | How many magnifiers there can be, which surfaces each gets and keeps, and that one prepared canvas shows any usual size at any distance as a canvas of its own would |
| | `magnifier_transition` | Reuse of pane canvases, child slots and colliders, and that a pane stays published with its last picture |
| | `native_surface_lifecycle` | The enforced order of allocation, attachment and retirement |
| | `native_journal`, `native_updates` | Journal lines before native calls; suppression of repeated updates |
| | `renderer_queue` | Emptying the renderer's command queue: pace, waiting for surface transactions, journal line, failures |
| | `renderer_check` | Asking the renderer before shapes and for a while after creations: healthy, stopped and unfamiliar answers, a late renderer, the journal line, measured time |
| | `guide_renderer` | Grab outlines as one instance per model, layout marker and axes: gated allocation, visibility, journal lines, teardown |
| | `gltf_lifecycle` | One instance for each touch model, and reuse of touch layers by later panes, after failures and after a cancelled load |
| Workspace | `workspace_store` | JSON recovery, legacy migration, archive contents, history and slot isolation, the place in the room, failed writes and retries |
| | `workspace_regressions` | Desktop framing, depth policy, origin transforms, saved layouts, cutouts, tracking recovery, and the place after a restart or a wake |
| | `screen_arrangement`, `monitor_management` | Snapping in the arrangement editor; display messages and layout reconciliation |
| Network and video | `rtp`, `annex_b` | Packet reordering and reassembly; keyframe detection |
| | `decoder_recovery` | Release and delayed replacement of failed codecs, over loopback; the end of a failed window stream; the frame size that it names |
| | `compositor_startup` | Release of the compositor's thread and EGL objects after a failed, late or interrupted start |
| | `pointer_protocol`, `pointer_dispatch` | Pointer and hello packets against the Rust fixture; outgoing queue and unmappable drag-release fallback over real UDP |
| | `host_discovery`, `connection_health` | Hosts with two network interfaces, preference for a steady USB cable; problem messages, the heat steps and the heat sensor |
| | `usb_relay` | The headset side of the USB relay over real sockets: frames, reply address, replaced control socket, loss, retry |
| | `audio_stream` | Order, reserve and recovery of desktop sound, with a simulated speaker, uneven arrival, loss, stalls and clock drift |
| | `patch_restart` | A desktop patch whose stream ended starts again while the same window is selected: delays, replaced renderer, end |
| | `video_output` | The size of the desktop video: kept between two windows, requested again until it is drawn at that size |
| | `capture_rebuild` | Replacing the compositor of a window capture: order, no waiting on main, panes leaving during it, room for submenus, failure |
| | `window_frames` | Which part of a captured frame a pane shows, what older hosts leave out, the menus on a popup sheet, covered areas on the desktop, first picture |
| | `control_ownership` | No step of an ended control loop after a disconnect or quick restart; video ports opened all or none |
| | `host_requests` | Focus, window and typing requests, telemetry text, cursor images, repeats of the cursor map, pacing of native submissions |
| | `display_requests` | Retries and reconciliation of display changes |
| | `frame_coalescing`, `soak_metrics` | One redraw for several producers; resource sample rates |

## Headset checks

| Command | What it does |
| --- | --- |
| `python3 client/android-xr/checks/video_compositor_device.py` | Compiles the `*Smoke.java` files against the installed debug APK and runs them with `app_process`. It opens no activity and sends no desktop input. By default it runs the compositor, idle decoder, sharpening, window patch, window handoff and Opus decoder smokes. The window handoff smoke fails if a window's patch stays away because the stream of the window before it is still ending. The window patch smoke fails if a window with an odd height is scaled by a single row, or if the padding of its frame shows. None of them plays sound. Select others with `FLOATDESK_DEVICE_CHECKS=WindowFanoutSmoke,VideoCropSmoke`. Needs JDK 17 or newer and `ffmpeg`. |
| `python3 scripts/check-xr-wake.py` | Suspends and wakes the headset with Floatdesk open and requires the same process to recover. |
| `python3 scripts/headset-matrix.py` | Runs the automatable device steps, asks the wearer about the rest and writes a dated result. A step without an answer is recorded as not run. |
| `python3 scripts/headset-matrix.py --soak-since "1 hour ago"` | Summarizes the minute samples of CPU, memory, frame rates and native surfaces from the host's journal. |

Build the debug APK and install that same build before running the smokes. They link against its classes.
With `--compile-only` the first command needs no headset. `verify.py --group android` runs it that way, so a change that
breaks a smoke, or a private name that it looks up, is noticed at once.

## Host checks

`verify.py --group integration` builds the release host and runs the `scripts/check-*.py` files listed in `verify.py`.
They start private Xvfb servers or stub commands and never touch the real desktop. They need Xvfb, KWin for X11, D-Bus
and PySide6. `check-usb-relay.py` connects like a headset on a cable and needs neither adb nor a sound server. With
`--pulse-server` and a private one it also checks sound. Do not run this group in a checkout whose `target/release/floatdesk` is in use by the live service.

`check-mouse-x11.py` (XTest buttons) and `check-static-stream.py` (RTP output of an idle desktop) are run by hand.

Some Rust tests are ignored by default. Those that draw or send input require `FLOATDESK_SYNTHETIC_DISPLAY=1` and a private
Xvfb. Never set that variable on the real desktop. `check-x11-private.py` runs them on its own servers, once more without
the DAMAGE extension, and `check-gaze-focus.py` runs those that need a window manager.

## Accepted baseline for native coordinates

The wearer confirmed two-point manipulation and contact alignment on 8 November 2026. The conversion is
`local = hitInfo.transform * (rawHit / activityRootScale)`. Compare with it before changing input coordinates, surface
ownership or scale conversion, and check center and edge contacts, repeated grabs and the native handles on the headset.
