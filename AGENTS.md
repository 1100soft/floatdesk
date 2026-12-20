# Floatdesk engineering notes

Floatdesk streams an X11/Plasma desktop to an Android XR headset (Samsung Galaxy XR) and lets the wearer place, magnify and drive it with hands and gaze. This file is the entry point for every agent. It records the architecture, the decisions that are load-bearing, the assumptions that have repeatedly been wrong, and the architect's running handoff.

Read before changing behavior:

1. [XR regression requirements](docs/xr-regression-requirements.md). This is the behavior contract. Later directions in it supersede earlier experiments recorded elsewhere.
2. [Architect handoff](docs/architect-handoff.md). Covers subsystem ownership, native lifecycle constraints and verification priorities.
3. [Crash-route inventory](docs/xr-crash-routes.md), before touching native surfaces, materials, colliders or wake.
4. [Deferred gesture issues](docs/gesture-issues.md), before touching pinch thresholds or gesture timing.
5. [Stability plan](docs/stability-plan.md), before refactoring native surfaces, `WorkspaceRuntime.kt`, the checks or the protocol.

`README.md` is current for host setup and commands, but parts of its feature descriptions are older. `CHANGES.md`, `docs/multi-monitor.md`, `docs/refactor-review-2026-11-16.md` and the reliability notes are history. They describe features that have since changed or been removed, such as floating magnifiers, Eye Mouse, per-output streams and Dynamic/gaze-driven viewed-area streaming. Do not restore behavior from them without checking the regression requirements.

## Defining principle: orientation independence

The wearer may be upright, reclining, lying on their back or side, or in any other position, and may change position between sessions. Nothing in placement, layout or orientation may reference gravity, the world's vertical axis or the tracking space's axes. "Horizontal", "vertical", "up" and "level" always mean the origin frame's axes, or the head's axes for head-relative UI. A session that ends sitting up and starts lying down must still show everything in front of the wearer. Treat any world-up vector, yaw-only rotation or "upright" correction in placement code as a bug.

## System map

```text
crates/protocol   FDC1 control datagrams (UDP, little-endian, VERSION 1), RTP H.264/HEVC, workspace math
crates/host       `floatdesk` binary: X11 capture, GStreamer encode, session, tray helpers
  session.rs + session/   streaming, window capture (window.rs), cursor (cursor.rs, cursor_map.rs),
                          window detail patching, transport, receiver
  platform/x11/           capture, windows.rs (companion-window grouping), typing.rs (XI2 activity),
                          monitor_pool (VKMS virtual screens), display/arrange, cursor
  platform/touchpad.rs    uinput two-contact touchpad for scrolling
client/android-xr Jetpack XR app (Kotlin, SceneCore, Compose spatial panels)
  WorkspaceRuntime.kt     `FloatdeskApp` composable: lifecycle, scene epochs, almost all runtime state
  WorkspaceSession.kt     XR session observation and wake/Full Space coordination (T2.2)
  WorkspaceInputGate.kt   focus, window-grab and Hand Mouse activation gates (T2.2)
  WorkspaceCursorPublication.kt  cursor topology publication and host lease handoff (T2.2)
  WorkspaceEyeTracking.kt eye handles, SDK reconfiguration and gaze rays (T2.2)
  WorkspaceHeadTracking.kt  viewpoint and device tracking handles (T2.2)
  WorkspaceToolbarUi.kt   toolbar and snap-grid panel composition and hit bounds (T2.2)
  WorkspacePinchCapture.kt  background pinch sampling outside the gesture loop (T2.2)
  WorkspaceShellPanels.kt  shell panel and popup composition (T2.2)
  WorkspaceFixedMagnifiers.kt  fixed magnifier composition (T2.2)
  WorkspaceReferencePane.kt  desktop reference pane composition (T2.2)
  WorkspaceHandTracking.kt  native hand snapshot collection and quality gate (T2.2)
  WorkspaceOriginInteraction.kt  origin grip acquisition, pending contact and release (T2.2)
  WorkspaceVideoOverlays.kt  desktop and reference overlay assembly (T2.1)
  WorkspaceAimRays.kt     aiming-beam endpoints on submitted geometry (T2.1)
  WorkspaceGestureDispatch.kt  batched pinch dispatch for grab, focus and Hand Mouse (T2.1)
  WorkspaceLayoutCommands.kt  layout history, slots, alignment and Reset support dispatch (T2.2)
  WorkspaceWindowSelection.kt  gaze focus, magnification and detail-patch selection (T2.1)
  ToolbarHover.kt         toolbar hover target arbitration (T2.1)
  ToolbarCommands.kt      toolbar focus and snap command geometry (T2.1)
  WorkspaceToolbarInteraction.kt  toolbar hover, grid presence and strip placement (T2.2)
  WorkspaceFocusFraming.kt  focus-reply bounds through submitted desktop mapping (T2.1)
  ShellPanelPlacement.kt   panel placement keys and shell popup anchors (T2.1)
  WorkspacePalmInteraction.kt  palm menu visibility, poke and gaze activation (T2.2)
  PalmInputEpoch.kt       palm-callback generation guard when hand tracking drops (T2.1)
  FocusRect.kt            logical desktop coordinates shared by focus, topology and checks (T2.1)
  MagnifierContacts.kt    pointer owners and workspace pane inclusion policy (T2.1)
  SubmittedSurfaces.kt, SubmittedDesktop.kt   presented pane/desktop registry (T1.3)
  DesktopSurfaceInteraction.kt  submitted-desktop contact projection (T2.1)
  SurfaceHit.kt           submitted-surface hit testing compiled whole by JVM checks (T2.1)
  DesktopScene.kt         desktop presentation; MonitorMesh/MonitorWarp spherical geometry
  WindowMagnification.kt, WindowMagnifierPanel.kt   magnifier selection and pane rendering
  MagnifierResources.kt   magnifier surface owner: lifecycle, texture, attach and retirement (T2.1)
  NativePaneReuse.kt      pane extent reuse, child slot retention, companion aperture size (T2.1)
  PaneTextureInitialization.kt  pane texture settle gated on NativeSurfaceLifecycle (T2.1)
  PoseMath.kt             shared pose/vector/quaternion helpers for JVM checks (T2.1)
  GrabGuide.kt            pure grab-guide, glow and idle pane-beam clearance (T2.1); renderer stays separate
  MouseDragBeam.kt        Hand Mouse drag-beam release contact state (T2.1)
  WindowMenuLayout.kt     shared window-menu layout compiled whole by JVM checks (T2.1)
  net/DeskConnection.kt   control channel, decoders, native mesh submission gate
  net/PointerDispatch.kt  outgoing pointer/pad coalescing and reconnect epoch isolation (T2.1)
  net/DisplayRequests.kt  single in-flight display mutation with retained operation IDs (T2.1)
  media/VideoAim.kt         overlay ink model compiled whole by JVM checks (T2.1)
  media/VideoCompositor.kt  EGL compositor: crops, cutouts, cursor/typing ink, overlays
  workspace/              WorkspaceModel.kt pure model; Workspace.kt persistence; WorkspacePlacement.kt reset/framing; DeskLayout.kt layout+reconcile (T2.1)
  checks/                 JVM and device regression scripts (see Verification)
scripts/          verify.py, host service management, tray, setup, integration checks
```

Data flow: the host captures the combined X11 arrangement as one desktop stream, plus window-based detail patches and per-window XComposite captures for magnifiers (TCP on control port + 2). Companion windows (menus, dialogs, children) share their owner's capture atlas and arrive as crops with per-frame metadata. The headset decodes with `MediaCodec`, composites through `VideoCompositor`, and presents on SceneCore `SurfaceEntity` custom meshes. Each magnifier that shows an owner gets its own companion panes and input identity while sharing that capture. Input goes back as pointer, click and touchpad datagrams. The host owns the real cursor position and its logical topology.

## Load-bearing design decisions

Each item below exists because the alternative failed on the headset. Do not reverse one without new device evidence and an update to the regression requirements.

**Geometry and composition**
- One geometry path. Startup, mode switches, source changes and layout preview all build geometry through the same `MonitorMesh`/`MonitorWarp`/`VideoGeometry` code. Spherical projection applies to every element that follows the flat/curved setting, with the viewer at the sphere center.
- Submitted geometry is the truth. Visible bounds, hit testing, cursor placement, overlay depth and desktop cutouts must use the geometry a surface actually submitted. They must not use authored, provisional or guessed geometry. Presented panes and desktops publish into `SubmittedSurfaces` (owned by `WorkspaceRuntime`, not `GrabTracking`). Cutouts, gaze, companion placement, cursor topology, desktop Hand Mouse/toolbar and foreground clearance read that registry. Authored geometry remains for layout edits and the initial native request. Desktop source mapping publishes on the submitted desktop record and is shared by the desktop cursor, window toolbars, typing labels and focus replies (`WorkspaceFocusFraming.focusReplyBounds`); direct decoding keeps the configured mapping because it has no compositor frame metadata. Image contacts on a submitted desktop share `SubmittedDesktop.pointerWorldPoint`. Still open under T1.3: remaining focus-preview geometry, two-hand acquisition that needs a same-frame contact and geometry snapshot, and the authored-fallback inventory for edit previews and initial attach (stability plan).
- Depth sorting of separately composited external video does not work. Foreground panes are made visible by cutting apertures in the desktop mesh (`foregroundCutout`, `clippedVideoGeometry`). Only panes that have presented opaque content may cut a hole. Stale, pending or decorative surfaces must never punch passthrough.
- Foreground fit for transient UI uses submitted geometry. For a retained curved aperture, clear both the visible aperture's triangle chords and the parent's full native canvas bounding box; an aperture alone can understate retained-mesh depth after canvas reuse. Preserve angular position and apparent size. Do not use a blanket forward offset. Shell popups (launcher, context menus, taskbar previews) clear every submitted magnifier, reference and shell-panel canvas they must sit in front of (`foregroundBelowKeys` → `foregroundMagnifierPopup` on those pane records), again clearing both aperture chords and the full retained canvas. A fixed curved magnifier that must move forward to clear the presented desktop keeps its angular footprint by scaling the retained canvas, input and submitted geometry together. Retained companion apertures take canvas-local width/height before SceneCore applies depth scale; world-fit sizes must not be written as canvas dimensions. Grab-guide decoration lifts along the view ray without moving the logical held pixel, and stays clear of desktop triangles (`GrabGuide.kt`). Idle magnifier hand beams clear the submitted desktop only where it lies in front on the same sightline (`visiblePaneBeamContact`); held Hand Mouse and window-drag beams keep the ordinary foreground-guide path. `GrabGuideRenderer.updateRays` draws caller-supplied endpoints and does not re-clear them. Details: [architect handoff](docs/architect-handoff.md#foreground-ordering-from-submitted-geometry).
- Depth order is policy in `workspace/WorkspacePlacement.kt` `ViewLayers`: desktop farthest, then magnifiers, panels and menus, then diagnostics nearest. Layers step in diopters.
- Reset desktop framing lives in `WorkspacePlacement.resetDesktopForViewer` / `restoreDesktopFraming`. Legacy view-center focus is detected and reframed there; the runtime wires viewer pose and monitor sources only. The workspace-regression check covers modern and legacy Reset paths without clearing fixed magnifiers.
- Focus framing lives in `focusDesktopRegion`. Fit the selected region inside the central view and cap scale to the authored unfocused desktop footprint, including on repeated focus. The runtime supplies that authored record.
- Desktop and reference overlay ink lives in `WorkspaceVideoOverlays`. Assembly uses the submitted desktop `sourceMapping` and `pointerWorldPoint`. `VideoAim` lives in `media/VideoAim.kt` so checks compile it whole. The runtime supplies typing, cursor and viewer state only (T2.1).
- Aiming-beam endpoints live in `WorkspaceAimRays`. Desktop contacts use submitted `pointerWorldPoint`; held window drags map the reference UV on the submitted reference mesh. Idle magnifier beams clear the submitted desktop through `visiblePaneBeamContact`. Held Hand Mouse and window-drag beams keep the ordinary foreground-guide path. `GrabGuideRenderer.updateRays` draws those endpoints. The runtime supplies contacts, grips, submitted geometry and hold/drag state only (T2.1).

**Native resource lifetime (highest crash risk)**
- Treat replacing a video surface, material, mesh or collider as a transaction. Detach the video producer and input first, then retire the geometry. SplitEngine `unknown material` aborts and custom-mesh setter faults have followed every shortcut here.
- Reuse surfaces across hide/show, ordinary pose updates and source changes. Curved panes keep a retained spherical canvas and move a transparent aperture inside it. Allocate a new immutable canvas only for a material size increase, authored resize or projection change.
- All native mesh submissions, including desktop curved-surface creation, go through `DeskConnection.tryNativeMeshUpdate`. It paces submissions across decoders and pauses them under thermal limits. `nativeVideoMesh` validates arrays and uploads independent triangles on purpose, because the indexed SDK path faulted.
- Every native create, shape, texture size, visibility, producer, collider and release call is recorded through `NativeJournal` (log tag `FloatdeskNative`) before it runs. A native abort kills the process, so only lines already in logcat survive. A new native call without a journal line is a review failure.
- Magnifier pane surfaces are owned by `MagnifierResources`, which drives `NativeSurfaceLifecycle` (`NativeVideoSurface.kt`): allocate, texture settle, attach, present, hide, retire. Texture settle goes through `initializeTexture` on that owner; producer and input attachment go through owner methods (`attachCapture`, `attachCurvedInput`, `attachFlatInput`) that refuse work before texture settle. Retirement detaches the producer, then input, then unparents geometry without disposing it. The native-surface-lifecycle check compiles that owner whole and exercises early-attach refusal plus queued retirement. Curved desktop surfaces in `MonitorWarp` track the same lifecycle inside the T1.4 scheduler; the Compose-owned flat output keeps its existing path (stability plan T1.2). Child region surfaces take the same gated texture-size stage before collider and producer attachment; skipping it left a 1×1 placeholder that never presented. `initializePaneTexture` in `PaneTextureInitialization.kt` takes the lifecycle and asserts `textureSettled()` before collider or producer attachment; the magnifier transition check exercises that helper with the lifecycle machine.
- Surface creation bursts are the leading crash route. Every journaled SplitEngine abort so far came 200 to 300 ms after new curved surfaces were created and their producers attached, before they presented. Never create, retire or replace several surfaces in the same frame. Pane and curved-desktop paths share a transaction scheduler (stability plan T1.4); formal Reset support and Mountlet stress runs remain open.
- Retired surfaces are unparented and never disposed, because disposing while SceneCore may hold the material crashed. They currently accumulate (stability plan T1.6). Do not add an immediate `dispose()` to fix that.
- `NativeNodeState` caches app-owned submissions. Invalidate it around native system manipulation.
- Curved support-pane input uses a retained triangle collider derived from the submitted video geometry. Attaching input directly to the custom video surface regressed hand aiming.

**Identity and ownership**
- Keys have different lifetimes: a layout slot or pane key (`menu:`, `popup:`, `system:` prefixes in `WorkspaceRuntime`), an X11 window ID, a captured region and a native surface. Never use one as another. A live child stays on the same native slot when siblings change. Depth comes from stacking order, not slot index.
- Companion child panes are per magnifier. Geometry and input use a pane key that includes the magnifier root (`menu:<childId>:<magnifierKey>`), while capture stays shared on the owner. Do not collapse children to a single global `menu:<id>` slot across magnifiers. Publish companion bounds from the compositor's decoded-frame metadata, not from queued packet arrival, so crop layout matches a drawable frame. The exact-size crop check still protects input geometry. A companion waits for its owner's submitted record before placing.
- `GrabTracking` stays pure hand/pose state for the JVM gesture harness. Do not hang Compose revision state or `SubmittedSurfaces` on it; keep the registry with runtime ownership and pass it explicitly.
- Window grouping is explicit only. Use X11 transient ownership, plus the named exceptions in the requirements: Thunderbird Compose, Brave extension popups, and Blender secondary windows joining the only main Blender window. Each exception is a pure link function in `platform/x11/windows.rs` with its own test, and a new exception must follow that pattern. Never group by app class, PID, overlap or recency alone.
- Every magnifier selection resolves to the owner, and a child is never magnified on its own. A child beyond `FarChildGap` (client `net/WorkspaceInfo.kt`) or `FAR_CHILD_GAP` (host `windows.rs`) is streamed from its own capture, flagged `detached`, and opens centered on the magnifier. The two constants are one rule and must change together. Out-of-parent context-menu presentation remains deferred (stability plan).
- The cursor topology is an axis-aligned 2D workspace map, independent of head pose and curvature. Hand Mouse sends host root pixels taken from the captured source region. The host (`cursor_map.rs`) owns the real cursor's position and logical space, and reports its owner key. The headset draws a separate cyan marker on that owner's submitted pane, while the cursor sprite in the video is a mirrored image. While an owning pane is temporarily absent (for example during capture restart), keep a stationary cursor's logical point. On the next physical move without that owner, continue from the nearest point on a surviving surface in the logical map; when the owner returns with new bounds, clamp to the nearest point in that pane if needed. A submitted cursor pane fully contained in the curved desktop routes through one desktop image projection onto source pixels (magnifiers, reference, panels and companions), preserving exact logical screen seams. Cursor map publication lives in `WorkspaceCursorPublication.kt`; `WorkspaceRuntime` wires it only. During a brief output handoff, keep the existing host lease rather than publishing an empty map.

**Placement and persistence**
- Target model, decided on 2026-11-29 (stability plan T1.5):
  - Every object, including the desktop, is a record holding a pose and size relative to the origin frame. Depth is a unitless diopter fraction of the viewing-distance range, and lateral position and size are that object's layer distance divided out, measured from the eye, so a range change keeps direction and apparent size. The palm menu stays at 0.40 m. Only layout edits write records.
  - The origin's world pose is runtime-only. One function, `seatOrigin`, places it from a persisted seat pose on cold start, wake, XR origin change, confirmed tracking loss and Reset desktop. It uses the head's full orientation, roll included, and never gravity.
  - Facing, projection, focus framing, fit and follow are derived each frame and never written back.
  - Saved layouts and history hold the records and the seat only, and restoring one leaves the origin where it is.
- Current code does not meet this yet:
  - The desktop is saved in absolute root space while support objects are origin-relative.
  - `store.viewerReference` takes the head pose every frame, and `restoreViewer` rebuilds the arrangement relative to the last saved head pose.
  - Shell panels, previews and the reference default are placed relative to the head.
  - Slots store absolute poses.

  Until T1.5 lands, do not add derived fields to `WorkspaceFile`, new `store.save` sites for derived changes, or any head-relative placement that gets saved. Do not extend `restoreViewer`, `rebaseLayoutHistory` or the anchor path, because they are being removed.
- Pure authored workspace types live in `workspace/WorkspaceModel.kt`; JSON load/save stays in `Workspace.kt`. JVM checks compile the model file whole without persistence slices.
- Monitor add/remove reconciliation lives in `workspace/DeskLayout.kt` as `reconcileMonitors`: keep poses for known `hostSourceId` values, refresh pixel size, and place new sources to the right without resetting the layout. The monitor-management check compiles that whole file.
- Shared pose, vector and quaternion helpers live in `PoseMath.kt`. Focus, gesture and workspace-regression checks compile that file whole rather than splicing helpers out of `WorkspaceInteraction.kt`.
- Reset support sizes visible magnifiers from each pane's submitted capture aspect (`SubmittedSurfaces`), and keeps the saved aspect for hidden magnifiers. Seating still uses the saved seat, not the live head pose.
- Persistence is `org.json` with `opt*` defaults and atomic temp-file writes. Add fields with defaults and never rename saved keys. `gaze_to_focus` intentionally backs the Gaze to magnify control, and `aim_to_magnify` is separate.
- The control protocol stays at `VERSION 1`. New fields are appended as length-checked trailing extensions (see the `MonitorStatus` decoder in `crates/protocol/src/control.rs`). Since 2026-11-27 both decoders (Rust and `net/Protocol.kt`) validate the fields they know and ignore any trailing bytes after them. `Cursor` is the exception, because its tail is pixel data, and `Workspace` is JSON. `MonitorStatus` extensions are tagged: tag 1 is the primary mask, roles and names, and an unknown tag is skipped. Builds from before that date still reject tails, so a new field reaches an older peer only once both sides run the tolerant decoders. Cover every extension in `compatibility_tests` in `control.rs` and in `checks/monitor_management.py`.

**Input**
- Resolve the owner and contact before interpreting a gesture. Pinch thresholds come from `PinchPolicy` and are shared by mouse, focus and grab. Palm buttons have separate tuning. A captured drag keeps its owner through hover loss and always releases the host button on cancel or pause. Palm menu callbacks use `PalmInputEpoch`: bump the generation when hand tracking becomes unavailable and reject stale callback generations. Outgoing pointer and touchpad datagrams go through `PointerDispatch`, which coalesces moves, preserves press/release edges, and clears queued input across connection epochs.
- Palm menu visibility, poke and gaze activation live in `WorkspacePalmInteraction`. Brief joint dropouts keep a tracked host for 120 ms; overlapping hands hide the menu; poke uses the opposite fingertip and never a stale pose. Gaze activation uses `PanelGazeInput`. `WorkspaceRuntime` wires `PalmInputEpoch` gating, action dispatch, layout and edit sessions, and Compose panel composition (T2.2).
- XR eye handles, fine-tracking configuration and gaze-ray sampling live in `WorkspaceEyeTracking`. Keep that platform maintenance outside the gesture coroutine body so ART can JIT the hot input loop. `WorkspaceRuntime` wires `update` and `rays` only (T2.2).
- Viewpoint and device tracking handles live in `WorkspaceHeadTracking`. `WorkspaceRuntime` reacquires and reads poses only (T2.2).
- Background pinch sampling lives in `WorkspacePinchCapture.captureWorkspacePinches`. Observe the SDK publisher and poll only when it stops emitting; never mutate scene or UI on the publisher thread. `WorkspaceRuntime` starts the capture scope only (T2.2).
- Window toolbar and snap-grid panel composition, hover state and published hit bounds live in `WorkspaceToolbarUi`. Toolbar hover target arbitration lives in `toolbarHoverTarget` (`ToolbarHover.kt`): gaze highlights a window only under system eye-and-hand aiming, and a companion child keeps its per-magnifier pane key. Hover selection, grid presence and strip placement live in `WorkspaceToolbarInteraction`; strip placement uses submitted pane anchors and foreground clearance. Toolbar focus and snap geometry live in `ToolbarCommands.kt`. `WorkspaceWindowToolbar` wires host window actions to the presented owner and then closes the toolbar. Focus requests still enter `requestFocus`, which maps through submitted desktop `sourceMapping`. `WorkspaceRuntime` supplies contacts, submitted geometry and magnifier add/remove callbacks only. The focus check compiles `ToolbarHover.kt` and `ToolbarCommands.kt` whole (T2.1/T2.2).
- Shell panel and popup composition lives in `WorkspaceShellPanels`. Placement keys live in `ShellPanelPlacement.panelPlacementKey`; popup anchors live in `shellPopupAnchor` (hovered panel, else nearest). Shell popups pass `foregroundBelowKeys` so fit uses submitted magnifier, reference and panel canvases. `WorkspaceRuntime` wires viewer, layout-mode edits and persistence callbacks only (T2.2/T2.1).
- Fixed magnifier composition lives in `WorkspaceFixedMagnifiers`. Slot selection, capture owner resolution and pane enablement stay there; `WorkspaceRuntime` wires pins, placement saves and hover only (T2.2).
- Desktop reference pane composition lives in `WorkspaceReferencePane`. Initial placement, enablement, desktop-mirror presentation and hover stay there; `WorkspaceRuntime` wires scene readiness, persistence saves and layout-mode edits only (T2.2).
- Native hand snapshot collection lives in `WorkspaceHandTracking`. Pinch, palm and grab inputs share one joint snapshot and the tracking-quality gate. `WorkspaceRuntime` samples through that owner only (T2.2).
- Origin grip acquisition, pending contact and release live in `WorkspaceOriginInteraction`. `WorkspaceRuntime` wires moved, started and finished callbacks only (T2.2).
- Aiming-beam endpoint calculation lives in `workspaceAimRays` (`WorkspaceAimRays.kt`). Desktop, magnifier, held-drag and toolbar-departed cases stay pure; the focus check compiles that file whole. `WorkspaceRuntime` supplies the current contacts and submitted records only (T2.1).
- Batched pinch dispatch lives in `WorkspaceGestureDispatch`. Window grab, focus and Hand Mouse keep their existing order and diagnostics. `WorkspaceRuntime` supplies samples, gates, aim and callbacks only. The focus check compiles that file whole (T2.1/T2.2).
- Layout history, slots, alignment and Reset support dispatch live in `executeLayoutCommand` (`WorkspaceLayoutCommands.kt`). The command skips work while a grab or magnifier move is in progress. Align, snap, face and auto-adjust use submitted visible pane footprints; Reset support gathers submitted capture aspects through `supportResetInputs`. `WorkspaceRuntime` supplies the busy gate, viewer, store and persistence callbacks only (T2.2).
- Gaze focus, magnifier selection and detail-patch selection live in `WorkspaceWindowSelection`. Gaze magnification yields while a pane, toolbar, grab or layout interaction holds input. `WorkspaceRuntime` supplies contacts, gates and host callbacks only. The focus check compiles that file whole (T2.1/T2.2).
- Which submitted panes are included lives in `workspacePaneIncluded` (`MagnifierContacts.kt`): reference, menu, shell and stored-magnifier rules stay pure and JVM-checked. `WorkspaceRuntime` wires scene and display-control state only (T2.1).
- Hand Mouse drag-beam release state lives in `MouseDragBeam`. Keep the last rendered aim contact through the release frame; clear it when a new drag starts without that aim. `WorkspaceRuntime` wires it only; the mouse-gesture check compiles the file whole (T2.1).
- Gesture threshold tuning is deferred at the user's request. Do not retune constants as a side effect of other work. Two-hand grab acquisition must not migrate onto a render-loop desktop submission alone; a future change needs a contact and geometry snapshot from the same native frame ([gesture issues](docs/gesture-issues.md)). Display add/remove/refresh requests use `DisplayRequests`: at most one in-flight operation, retries keep the original operation ID, and a timed-out mutation reconciles by querying host state rather than assuming failure.

**Host**
- Never create or remove XInput master devices. Removing one crashed the Plasma session.
- Keep the paced follow-up frame after an isolated change, low virtual refresh rates, monitor-layout notifications and output identity by connector rather than primary flag.
- Do not trade magnifier image quality for thermals. A 30 FPS cap is acceptable.
- Streaming detail is window-based patches for selected windows. Do not restore Dynamic/gaze-driven viewed-area quality or the retired native detail atlas.

## Assumptions that have been wrong

- "The build passes and frames decode, so it works." Composition, depth, hit areas and input need a headset observation. Report them as unverified otherwise.
- An empty ADB list is a host observation. Restart ADB and check USB enumeration as described in [the headset connection rule](.cursor/rules/adb-headset.mdc). Even when both are empty, report that the host cannot see the headset. The wearer confirms the physical cable state.
- "A pane reporting ready means its geometry is final." Readiness, first presentation and the cutout update are separate steps, and the cutout is deferred deliberately (`deferNativeMeshUpdates`).
- "One crash fix covers the signature." The same SplitEngine abort has occurred on cold start, wake, child spawn and resize. Record each recurrence as the crash-route inventory describes.
- "An X11 window ID identifies a pane." IDs change. Layout slots and pane keys persist.
- "Support objects are saved relative to the desktop" (README) or "everything is in one frame." Support records are origin-relative, while the desktop and control panel are absolute root poses. Read `saveFixedMagnifier` and `restoreViewer` before touching placement.
- "The world's vertical axis is up." The wearer may be lying down. Layout Align (`axisAlignedRotation`) currently makes this mistake by snapping to world vertical, and it is a known violation scheduled in T1.5.
- "Reset support can size from saved magnifier aspect alone." After Reset, two Mountlet magnifiers with different saved aspects both showed the same tall capture at mismatched extents. Reset seats from the saved seat (not the live head). Visible magnifiers take the submitted capture aspect; hidden ones keep the saved aspect.
- "The 32 ms texture-initialization wait makes surface creation safe." Panes have it and still abort when several are created together.
- "The journal will be there after a crash." The logcat main buffer rotates, and one Filament overflow lost its journal tail that way. Run `scripts/xr-crash-report.py` promptly after a crash. `adb logcat -c` erases the evidence, so never run it.
- "Removed features are missing features." Eye Mouse, floating magnifiers, whole-image one-hand grab, per-output streams and Dynamic/gaze-driven viewed-area streaming were removed on purpose.
- "Renaming a Kotlin declaration is safe if it compiles." Many JVM checks splice production source by string markers (for example `marker(w,'internal data class Pose')`) or assert on source text. A missing marker now fails with the check name and the marker text. Run the checks after moving or renaming code.

## Rules for implementation agents

- Check `git status` and recent history first. Other agents work concurrently in this tree. Keep their changes unless you have a concrete reason to revise them, and say so when you do.
- Find the owning module in the architect handoff's ownership table and preserve its contract. If a change needs a second per-mode or per-pane path, centralize the shared policy first.
- For a regression, name the behavior that was lost, add a focused check for the invariant where possible, and update the regression requirements in the same change.
- Keep pure mapping and arbitration logic outside Compose and SceneCore so checks can run it on the JVM.
- Match the surrounding style. Client Kotlin is dense, with compact one-line functions and few comments, and the docs use plain full sentences. Comments state constraints the code cannot show.
- Do not commit `.agent-artifacts/`, which holds local captures, logs and APKs.

## Review checklist

- Does any path substitute authored or provisional geometry where submitted geometry is required?
- Is any native surface, material or collider replaced or disposed while a producer, collider or the renderer can still reference it? Does every new mesh submission go through the gate, and is every new native call journaled?
- Can the change create, retire or replace more than one native surface in the same frame (batch actions such as Reset support, mode switches or wake)?
- Can the change write a derived pose to the workspace file, or place a saved object relative to the head instead of the origin?
- Does any placement or alignment use gravity, the world's vertical axis or a yaw-only rotation? It must use the origin's axes, or the head's axes for head-relative UI.
- Are paint, input and readiness keyed to the same pane and frame? Are X11 IDs, slots and surfaces kept distinct?
- Are persisted keys and protocol fields backward compatible?
- Do flat and curved, startup and mode switch, and normal and enlarged desktops all take the same path?
- Does the change reintroduce a removed feature or retune deferred gesture constants?
- Does the report separate check results from headset observations, and list what still needs the device?

## Verification

- `python3 scripts/verify.py` runs the Rust (fmt, tests, clippy `-D warnings`), Python (ruff) and JVM groups sequentially with bounded memory. Add `--group android` for the debug build and lint, and `--group integration` for the host release build and private-X checks. Use `--only jvm-<name>` to select individual checks. The input, placement and geometry subset is `--group jvm --only jvm-focus_interaction --only jvm-gestures --only jvm-workspace_regressions`.
- JVM checks compile extracted production code with platform substitutes. They cannot validate SceneCore rendering, native hit coordinates, tracking or the compositor.
- Headset work uses `~/Android/Sdk/platform-tools/adb` outside the sandbox. Run `scripts/headset-matrix.py` for the device matrix. It records wearer scenarios as `not-run` unless the wearer answers, and calls `scripts/xr-crash-report.py` on a new crash. Reports go to `.agent-artifacts/crash-reports/`, and each crash belongs in the crash-route inventory with its report path.
- Environment: run the Android build with `GRADLE_USER_HOME=$HOME/.gradle` outside the sandbox, because the sandbox points Gradle at an empty cache. Run the integration group outside the sandbox, because its checks signal child processes. Never use `git stash`, because other agents work in this tree.

## Architect handoff state

This section is for whoever holds the architect role next. Update it at the end of every architect session: replace the state snapshot, and add a line to the decision log for each new decision.

**Role.** Keep this file, the architect handoff and the regression requirements consistent with the code and the user's latest direction. Triage crashes into the crash-route inventory. Steer refactors toward the handoff priorities in small, behavior-preserving steps. Feature agents implement. The architect records contracts, reviews them against this file, and does not silently rewrite their work.

**State as of 2026-11-27 evening (architect review).** HEAD is `e7b6dd1` (Checkpoint a relatively stable native lifecycle and layout seating). It contains the stability work and the layout changes: layout mode no longer has separate one-hand and two-hand switches, and the one-hand drag removes the line-of-sight component. Uncommitted work by another agent adds the far-child rule (`FarChildGap`/`FAR_CHILD_GAP`, `detached` capture metadata), Blender secondary-window grouping, owner resolution for uncatalogued menus, and matching doc entries. `python3 scripts/verify.py` passes 34 of 34 on this tree. The Android build and headset were not run in this review. The implementer's evidence and wearer steps are in [the stability findings](docs/stability-findings-2026-11-27.md). The architect's verdicts and decisions are in the "Architect review" section of the stability plan.

**Implementation follow-up, 2026-11-30.** The wearer confirmed launch and wake repositioning and the viewing-distance setting. T1.4 remains open. The wearer reported that Reset support appears stable after staged texture initialization and authorized work on the Mountlet child. The curved desktop and panes share the allocation scheduler, but fresh SplitEngine aborts occurred with serialized allocations. The [crash inventory](docs/xr-crash-routes.md#journaled-startup-abort-after-serialized-allocation-30-november-2026-evening) records the journal evidence. The headset matrix includes the ten-press Reset support run and the large curved resize-handle check. The gray screen after long standby and the reported increase in cooling pauses still need an attributable trace.

**State as of 2026-12-01 (architecture record after `d81bbb5`).** Companion children present per magnifier with shared owner capture. Wearer confirmed Mountlet Files in one magnifier and the two-magnifier build. Child surfaces use staged backing init under the existing ticket. Formal three-cycle Mountlet stress and out-of-parent context menus remain open. Details: [stability plan](docs/stability-plan.md) deferred-issue note and T1.4 status.

**State as of 2026-12-02 (architecture record after `0953b70`).** T1.3 first migration: `SubmittedSurfaces` publishes presented pane geometry for cutouts, input, companion placement and cursor topology (`1215bed`). Correction `0953b70` keeps that registry off `GrabTracking` so the JVM gesture harness stays Compose-free. Desktop/desktop-reference mapping and authored-geometry fallback inventory remain open. Physical-mouse wobble remains unverified. Details: [stability plan](docs/stability-plan.md) T1.3 status.

**State as of 2026-12-03 (architecture record after `7022bbf`).** Checkpoint retires Dynamic/gaze-driven streaming for window-based detail patches. Desktop owners publish `SubmittedDesktop` pose/extent/mesh; Hand Mouse, toolbar, gaze arbitration, cutouts and foreground clearance consume it. Shared foreground fit clears a parent's full retained canvas as well as aperture chords (wearer-confirmed for short Mountlet Files). Two-hand grab acquisition migration was reverted; same-frame contact+geometry remains required. Remaining T1.3 consumers and crash/thermal routes during child transitions are open. Details: [stability plan](docs/stability-plan.md) T1.3, [architect handoff](docs/architect-handoff.md#foreground-ordering-from-submitted-geometry), [crash-route inventory](docs/xr-crash-routes.md).

**State as of 2026-12-03 (architecture record after `fb410e3`).** Reconcile merge joins `f13819f` nearest-surface physical-cursor recovery onto `e5fc257` desktop `SubmittedSurfaces` / Dynamic-retirement architecture. Host cursor map preserves a stationary logical point across short owner gaps and resumes from the nearest surviving surface; regression contract remains in [mouse topology](docs/xr-regression-requirements.md).

**State as of 2026-12-03 (architecture record after `1fccaef`).** `GrabGuide.kt` holds pure grab-guide and foreground-glow geometry so gesture and resize-beam checks compile it whole (T2.1); `GrabGuideRenderer` keeps native decoration only. Ancestor `e9a1156` keeps fixed curved magnifier angular footprint under desktop clearance. Details: [stability plan](docs/stability-plan.md) T2.1, [regression requirements](docs/xr-regression-requirements.md).

**State as of 2026-12-03 (architecture record after `6e56986`).** Integration merge joins the companion-aperture / contained-cursor / Ruff-format line (`262e79f` and ancestors) onto GrabGuide ownership at `df8083e`. Canvas-local companion aperture sizing and contained desktop-image cursor projection remain in force with the GrabGuide T2.1 extract.

**State as of 2026-12-04 (architecture record after `fe3edd1`).** `NativePaneReuse.kt` holds pane extent reuse, retained child slots and `companionApertureSize` so `magnifier_transition` compiles them whole (T2.1). Restores missing upstream ownership for `FocusRect`, `WorkspaceSession`/`WorkspaceInputGate`, and curved-desktop `NativeSurfaceLifecycle` tracking that were present in code but not ancestors of the reconcile tip. Details: [stability plan](docs/stability-plan.md) T2.1/T2.2.

**State as of 2026-12-04 (architecture record after `ef74383`).** Merge of reviewed wake/cursor verification (`545e641`) onto `origin/wip` keeps `NativePaneReuse` T2.1 status and records `WorkspaceCursorPublication` ownership with wearer-confirmed pane-edge cursor handoff. Full standby still has an intermittent missing-renderable abort, with one confirmed same-process recovery. Details: [stability plan](docs/stability-plan.md) T2.2, [crash-route inventory](docs/xr-crash-routes.md#full-standby-wake-abort-4-december-2026).

**State as of 2026-12-04 (architecture record after `83201ff`).** Merge of reviewed DeskLayout/SurfaceHit whole-file checks (`999f90a`) onto the WorkspaceCursorPublication tip (`420a3c6`). `workspace/DeskLayout.kt` and `SurfaceHit.kt` are T2.1 compile units alongside NativePaneReuse; cursor publication ownership from `ef74383` remains in force. Details: [stability plan](docs/stability-plan.md) T2.1/T2.2.

**State as of 2026-12-04 (architecture record after `184ad06`).** Merge of pointer transport, display-request dispatch and palm-input epoch extracts (`81b0228` and ancestors) onto the DeskLayout tip. `PointerDispatch`, `DisplayRequests` and `PalmInputEpoch` are T2.1 ownership units; DeskConnection wires them. Wearer confirmed Settings → Workspace refresh. Details: [stability plan](docs/stability-plan.md) T2.1.

**State as of 2026-12-04 (architecture record after `b384e97`).** `PoseMath.kt` holds shared pose/vector/quaternion helpers so focus, gesture and workspace-regression checks compile them whole (T2.1). Ancestor `84786d6` splits pure `WorkspaceModel.kt` from JSON persistence in `Workspace.kt`; `72ace75` keeps `reconcileMonitors` in `DeskLayout.kt`. Details: [stability plan](docs/stability-plan.md) T2.1.

**State as of 2026-12-10 (architecture record after `7deb70c`).** Reset support sizes visible magnifiers from submitted pane source aspect and keeps saved aspect for hidden magnifiers. JVM check covers two slots with different saved aspects presenting the same tall capture. PoseMath/WorkspaceModel/`reconcileMonitors` ownership from the `b384e97` line is restored on this tip. Details: [stability plan](docs/stability-plan.md) T1.4 wearer stress follow-up, [regression requirements](docs/xr-regression-requirements.md).

**State as of 2026-12-10 (architecture record after `517631c`).** Focus replies map host regions through the submitted desktop `sourceMapping`, the same registry path as the desktop cursor and window toolbars. Direct decoding keeps `DeskConnection.directDesktopMapping` because it has no compositor frame metadata. Remaining T1.3 gaps are two-hand/focus previews and the authored-fallback inventory. Reconcile tip `be1cfc0` joins that reviewed mapping onto `origin/wip` while preserving Reset-aspect and PoseMath ownership. Details: [stability plan](docs/stability-plan.md) T1.3.

**State as of 2026-12-11 (architecture record after `ebae573`).** XR eye resources live in `WorkspaceEyeTracking`: handles, SDK reconfiguration, unavailable-eye notice and gaze rays. Keeping that maintenance out of the gesture coroutine body lets ART JIT the hot input loop. `WorkspaceRuntime` wires `update` and `rays` only (T2.2). Tip `0b6b333` also carries prior extracts (`MouseDragBeam`, idle pane-beam clearance, pane-texture settle) whose architecture commits were not ancestors of this reconcile; those contracts are restored here. Details: [architect handoff](docs/architect-handoff.md).

**State as of 2026-12-11 (architecture record after `2af53cd`).** `WorkspaceToolbarUi` owns toolbar and snap-grid panel composition and publishes their hit bounds; `WorkspaceRuntime` wires selection and window actions only (T2.2). Ancestor `ebae573` keeps XR eye resources in `WorkspaceEyeTracking` outside the gesture coroutine. Tip `0b6b333` also carries MouseDragBeam, idle pane-beam clearance and pane-texture settle contracts restored here because their architecture commits were not ancestors of this reconcile. Details: [stability plan](docs/stability-plan.md) T2.2.

**State as of 2026-12-11 (architecture record after `103b02e`).** Submitted-pane inclusion policy lives in `workspacePaneIncluded` (`MagnifierContacts.kt`) for whole-file focus checks; the runtime wires scene and display-control state only. Magnifier surfaces remain owned by `MagnifierResources` (texture settle, attach, and retirement without dispose). Head-tracking handles and background pinch sampling live in `WorkspaceHeadTracking` and `WorkspacePinchCapture`. Reconcile onto `origin/wip` preserves WorkspaceToolbarUi and WorkspaceEyeTracking ownership already on the tip. Details: [stability plan](docs/stability-plan.md) T2.1/T2.2.

**State as of 2026-12-11 (architecture record after `edee568`).** Reset desktop framing lives in `WorkspacePlacement.resetDesktopForViewer` / `restoreDesktopFraming` for whole-file workspace-regression checks; the runtime wires viewer pose and sources only. Focus replies map through `WorkspaceFocusFraming.focusReplyBounds` on submitted desktop `sourceMapping`, and desktop image contacts share `SubmittedDesktop.pointerWorldPoint`. Reconcile onto `origin/wip` preserves WorkspaceEyeTracking, WorkspaceHeadTracking, WorkspaceToolbarUi and WorkspacePinchCapture ownership already on the tip. Details: [stability plan](docs/stability-plan.md) T2.1/T2.2.

**State as of 2026-12-19 (architecture record after `8406db9`).** Shell panel and popup composition lives in `WorkspaceShellPanels`; the runtime wires viewer, layout-mode edits and persistence callbacks only. Popup anchors live in `ShellPanelPlacement.shellPopupAnchor` (hovered panel, else nearest) beside existing placement keys. Missing ancestor ownership for Reset framing, focus-reply mapping, MagnifierResources and related extracts is restored on this tip. Details: [stability plan](docs/stability-plan.md) T2.1/T2.2.

**State as of 2026-12-19 (architecture record after `1d145ae`).** Shell popups fit ahead of submitted magnifier, reference and panel canvases. `WorkspaceShellPanels` supplies `foregroundBelowKeys`; `WindowMagnifierPanel` fits through `foregroundMagnifierPopup` using submitted pane records, clearing both aperture chords and the full retained canvas while preserving apparent placement and size. Details: [regression requirements](docs/xr-regression-requirements.md), [architect handoff](docs/architect-handoff.md#foreground-ordering-from-submitted-geometry).

**State as of 2026-12-20 (architecture record after `33c3de0`).** Fixed magnifier composition lives in `WorkspaceFixedMagnifiers`; the runtime wires pins, placement saves and hover only. Missing ancestor ownership for shell panels, popup foreground fit and related extracts is restored on this tip. Details: [stability plan](docs/stability-plan.md) T2.2.

**State as of 2026-12-20 (architecture record after `781efa8`).** Desktop reference pane composition lives in `WorkspaceReferencePane`; the runtime wires scene readiness, persistence saves and layout-mode edits only. Missing ancestor ownership for fixed magnifiers, shell panels, popup foreground fit and related extracts is restored on this tip. Details: [stability plan](docs/stability-plan.md) T2.2.

**State as of 2026-12-20 (architecture record after `7b215d4`).** Desktop and reference overlay assembly lives in `WorkspaceVideoOverlays`; `VideoAim` lives in `media/VideoAim.kt` for whole-file checks. Focus framing caps to the authored unfocused desktop footprint. Native hand snapshots live in `WorkspaceHandTracking`; origin grip lives in `WorkspaceOriginInteraction`. Missing ancestor ownership for reference, fixed magnifiers, shell panels and related extracts is restored on this tip. Details: [stability plan](docs/stability-plan.md) T2.1/T2.2, [regression requirements](docs/xr-regression-requirements.md).

**State as of 2026-12-20 (architecture record after `2fc7c28`).** Aiming-beam endpoints live in `WorkspaceAimRays`; desktop contacts use submitted `pointerWorldPoint`, held window drags use the submitted reference mesh, and idle magnifier beams keep `visiblePaneBeamContact` clearance. The runtime wires contacts and submitted geometry only. Missing ancestor ownership for overlay, hand-snapshot, origin-grip, reference, fixed-magnifier, shell-panel and related extracts is restored on this tip. Details: [stability plan](docs/stability-plan.md) T2.1/T2.2.

**State as of 2026-12-20 (architecture record after `6ba7fea`).** Batched pinch dispatch lives in `WorkspaceGestureDispatch`; window grab, focus and Hand Mouse keep their existing order. The runtime supplies samples, gates, aim and callbacks only. Missing ancestor ownership for aiming-beam, overlay, hand-snapshot, origin-grip, reference, fixed-magnifier, shell-panel and related extracts is restored on this tip. Details: [stability plan](docs/stability-plan.md) T2.1/T2.2.

**State as of 2026-12-20 (architecture record after `e6e5104`).** Batched pinch dispatch lives in `WorkspaceGestureDispatch`; window grab, focus and Hand Mouse keep their existing order. Layout history, slots, alignment and Reset support dispatch live in `WorkspaceLayoutCommands`; the runtime wires the busy gate, viewer, store and persistence callbacks only. Missing ancestor ownership for aiming-beam, overlay, hand-snapshot, origin-grip, reference, fixed-magnifier, shell-panel and related extracts is restored on this tip. Details: [stability plan](docs/stability-plan.md) T2.1/T2.2.

**State as of 2026-12-20 (architecture record after `2f78b32`).** Gaze focus, magnifier selection and detail-patch selection live in `WorkspaceWindowSelection`. Toolbar hover arbitration lives in `ToolbarHover`; hover selection, grid presence and strip placement live in `WorkspaceToolbarInteraction` on submitted pane anchors. The runtime wires contacts, submitted geometry and window actions only. Missing ancestor ownership for layout commands, gesture dispatch, aiming-beam and related extracts is restored on this tip. Details: [stability plan](docs/stability-plan.md) T2.1/T2.2.

**State as of 2026-12-20 (architecture record after `a3a7717`).** Toolbar focus and snap geometry live in `ToolbarCommands`. `WorkspaceWindowToolbar` wires host window actions to the presented owner; focus requests still map through submitted desktop `sourceMapping` in `requestFocus`. The runtime wires magnifier add/remove callbacks only. Missing ancestor ownership for toolbar hover, window selection, layout commands and related extracts is restored on this tip. Details: [stability plan](docs/stability-plan.md) T2.1/T2.2.

**State as of 2026-12-20 (architecture record after `1c0a6c2`).** Palm menu visibility, poke and gaze activation live in `WorkspacePalmInteraction`. Brief joint dropouts keep a tracked host for 120 ms; overlapping hands hide the menu; poke uses the opposite fingertip and never a stale pose. Gaze activation uses `PanelGazeInput`. The runtime wires `PalmInputEpoch` gating, action dispatch, layout and edit sessions, and Compose panel composition. Missing ancestor ownership for toolbar commands, hover, window selection and related extracts is restored on this tip. Details: [stability plan](docs/stability-plan.md) T2.2.

**What the headset has shown since the journal landed.**
- Four SplitEngine aborts were attributed. All four followed curved surface creation with the producer attached before presentation, and the worst case was one Reset support press rebuilding four panes in one frame.
- One Filament overflow followed many child-pane creations, but its journal tail had rotated out of logcat.
- Later journaled startup aborts and Filament overflows still recur around child canvas replacement and Layout resize; see the crash-route inventory. Corner allocation during video transactions was deferred after a Layout resize abort.
- Mountlet companion presentation and short-child foreground depth confirmed; formal stress runs and child-transition crash/thermal attribution remain open.
- Full standby on 4 December produced one missing-renderable abort and one wearer-confirmed recovery in the same process and scene generation; the abort remains intermittent.
- Wearer confirmed physical cursor transfers both ways at the visible pane edge without jumping after the cursor-publication extract.
- Several regressions the user deferred are listed in the plan's review section.

**Open priorities.** The [stability plan](docs/stability-plan.md) is the ordered task list. The next order (revised on 2026-11-29) is:
1. T1.5: finish remaining origin-relative verification gaps called out in the plan.
2. T1.4: finish serialized native surface transactions and the headset stress gate (including Mountlet open/close cycles).
3. T1.6: bound retired surfaces after measurement.
4. T1.3: finish two-hand/focus previews and remove authored fallbacks.
5. T1.2: finish headset verification of the curved-desktop lifecycle path.
6. T2.1/T2.2: continue whole-file check extraction and `WorkspaceRuntime` decomposition.

Keep the plan's status table current. T1.4 is complete only when ten consecutive Reset support presses and three Mountlet child open/close cycles pass on the headset.

**Decision log.** Newest first. Each entry gives the date, the decision and why.
- 2026-12-20: Palm menu visibility, poke and gaze activation live in `WorkspacePalmInteraction`. Brief joint dropouts keep a tracked host for 120 ms; overlapping hands hide the menu; poke uses the opposite fingertip and never a stale pose. Gaze activation uses `PanelGazeInput`. Runtime wires `PalmInputEpoch` gating, action dispatch, layout and edit sessions, and Compose panel composition (T2.2).
- 2026-12-20: Toolbar focus and snap geometry live in `ToolbarCommands.kt`. `WorkspaceWindowToolbar` wires host window actions to the presented owner and then closes the toolbar. Focus requests still map through submitted desktop `sourceMapping` in `requestFocus`. Runtime wires magnifier add/remove callbacks only. JVM focus checks compile `ToolbarCommands.kt` whole (T2.1/T2.2).
- 2026-12-20: Toolbar hover target arbitration lives in `toolbarHoverTarget` (`ToolbarHover.kt`). Gaze highlights a window only under system eye-and-hand aiming; a companion child keeps its per-magnifier pane key. Hover selection, grid presence and strip placement live in `WorkspaceToolbarInteraction` and use submitted pane anchors. Runtime wires contacts, submitted geometry and window actions only. JVM focus checks compile `ToolbarHover.kt` whole (T2.1/T2.2).
- 2026-12-20: Gaze focus, magnifier selection and detail-patch selection live in `WorkspaceWindowSelection`. Gaze magnification yields while a pane, toolbar, grab or layout interaction holds input. Runtime supplies contacts, gates and host callbacks only. JVM focus checks compile that file whole (T2.1/T2.2).
- 2026-12-20: Layout history, slots, alignment and Reset support dispatch live in `WorkspaceLayoutCommands`. Skip while a grab or magnifier move is in progress. Alignment uses submitted visible pane footprints; Reset support gathers submitted capture aspects through `supportResetInputs`. Runtime wires the busy gate, viewer, store and persistence callbacks only (T2.2).
- 2026-12-20: Batched pinch dispatch lives in `WorkspaceGestureDispatch`. Window grab, focus and Hand Mouse keep their existing order and diagnostics. Runtime supplies samples, gates, aim and callbacks only. JVM focus checks compile that file whole (T2.1/T2.2).
- 2026-12-20: Aiming-beam endpoints live in `WorkspaceAimRays`. Desktop contacts use submitted `pointerWorldPoint`; held window drags map on the submitted reference mesh. Idle magnifier beams use `visiblePaneBeamContact`; held Hand Mouse and window-drag beams keep the ordinary foreground-guide path. JVM focus checks compile that file whole (T2.1).
- 2026-12-20: Desktop and reference overlay assembly lives in `WorkspaceVideoOverlays`. Ink uses submitted desktop `sourceMapping` and `pointerWorldPoint`. `VideoAim` lives in `media/VideoAim.kt`; JVM checks compile both whole (T2.1).
- 2026-12-20: Origin grip acquisition, pending contact and release live in `WorkspaceOriginInteraction`. Runtime wires moved, started and finished callbacks only (T2.2).
- 2026-12-20: Native hand snapshot collection lives in `WorkspaceHandTracking`. Pinch, palm and grab share one joint snapshot and the tracking-quality gate (T2.2).
- 2026-12-20: Focus framing caps the selected region to the authored unfocused desktop footprint, including on repeated focus. `focusDesktopRegion` owns that cap; the runtime supplies the authored record.
- 2026-12-20: Desktop reference pane composition lives in `WorkspaceReferencePane`. Runtime wires scene readiness, persistence saves and layout-mode edits only (T2.2).
- 2026-12-20: Fixed magnifier composition lives in `WorkspaceFixedMagnifiers`. Runtime wires pins, placement saves and hover only (T2.2).
- 2026-12-19: Shell popups clear submitted magnifier, reference and shell-panel canvases via `foregroundBelowKeys` and multi-owner `foregroundMagnifierPopup`. Fit uses submitted pane records, aperture chords and full retained canvas bounds, and keeps apparent placement and size.
- 2026-12-19: Shell panel and popup composition lives in `WorkspaceShellPanels`. Runtime wires viewer, layout-mode edits and persistence only (T2.2). Popup anchors live in `ShellPanelPlacement.shellPopupAnchor`: prefer the hovered panel, else the nearest; JVM focus checks cover that policy (T2.1).
- 2026-12-11: Reset desktop framing lives in `WorkspacePlacement.resetDesktopForViewer` / `restoreDesktopFraming`. Legacy view-center focus is detected and reframed there; JVM workspace regressions cover modern and legacy Reset without clearing fixed magnifiers (T2.1).
- 2026-12-11: Focus replies map host regions through `WorkspaceFocusFraming.focusReplyBounds` on the submitted desktop `sourceMapping`. Desktop image contacts share `SubmittedDesktop.pointerWorldPoint` (T2.1).
- 2026-12-11: Submitted-pane inclusion policy lives in `workspacePaneIncluded` (`MagnifierContacts.kt`). Reference, menu, shell and stored-magnifier rules stay pure; the focus check covers them, and `WorkspaceRuntime` wires scene and display-control state only (T2.1).
- 2026-12-11: Background pinch sampling lives in `WorkspacePinchCapture.captureWorkspacePinches`. Observe the SDK publisher and poll only when it stops; never mutate scene or UI on the publisher thread (T2.2).
- 2026-12-11: Viewpoint and device tracking handles live in `WorkspaceHeadTracking`. `WorkspaceRuntime` reacquires and reads poses only (T2.2).
- 2026-12-11: Magnifier native surfaces are owned by `MagnifierResources`. Texture settle, producer and input attach through owner methods that refuse work before texture settle; retirement detaches producer then input, then unparents geometry without disposing it. The native-surface-lifecycle check compiles that owner whole (T2.1).
- 2026-12-11: Window toolbar and snap-grid panel composition, hover state and published hit bounds live in `WorkspaceToolbarUi`. `WorkspaceRuntime` wires selection timing and window actions only (T2.2).
- 2026-12-11: XR eye handles, fine-tracking configuration and gaze rays live in `WorkspaceEyeTracking`, outside the gesture coroutine body so ART can JIT the hot input loop. `WorkspaceRuntime` wires `update` and `rays` only (T2.2).
- 2026-12-11: Idle magnifier hand beams clear the submitted desktop only where it lies in front on the same sightline (`visiblePaneBeamContact` in `GrabGuide.kt`). `GrabGuideRenderer.updateRays` draws caller-supplied endpoints and does not re-clear them.
- 2026-12-11: Hand Mouse drag-beam release state lives in `MouseDragBeam`. Keep the last rendered aim contact through the release frame; clear it when a new drag starts without that aim. JVM checks compile that file whole (T2.1).
- 2026-12-11: Pane texture readiness lives in `PaneTextureInitialization.initializePaneTexture`, which takes `NativeSurfaceLifecycle` and asserts `textureSettled()` before collider or producer attachment. Call sites must not re-check settle separately.
- 2026-12-10: Focus replies map host regions through the submitted desktop `sourceMapping` shared with the desktop cursor and toolbars. Direct decoding retains the configured mapping via `directDesktopMapping`.
- 2026-12-10: Reset support sizes visible magnifiers from each pane's submitted capture aspect and keeps the saved aspect for hidden magnifiers. Saved aspect alone left Mountlet slots at mismatched extents after Reset.
- 2026-12-04: Shared pose, vector and quaternion helpers live in `PoseMath.kt`. JVM checks compile that file whole (T2.1) instead of splicing helpers from `WorkspaceInteraction.kt`.
- 2026-12-04: Pure authored workspace types live in `workspace/WorkspaceModel.kt`; JSON persistence stays in `Workspace.kt`. Checks compile the model file whole (T2.1).
- 2026-12-04: Monitor source reconciliation (`reconcileMonitors`) lives in `workspace/DeskLayout.kt` beside default placement. Preserve poses for known `hostSourceId` values when displays are added or removed; JVM checks compile that whole file (T2.1).
- 2026-12-04: Outgoing pointer and touchpad transport lives in `PointerDispatch`. Coalesce moves, preserve press/release edges, and clear queued input across connection epochs (T2.1).
- 2026-12-04: Display add/remove/refresh uses `DisplayRequests` with at most one in-flight operation. Retries keep the original operation ID; a timed-out mutation reconciles by querying the host (T2.1).
- 2026-12-04: Palm menu callbacks are gated by `PalmInputEpoch`. Bump the generation when hand tracking becomes unavailable and reject stale callback generations (T2.1).
- 2026-12-04: Default desktop monitor placement lives in `workspace/DeskLayout.kt`. JVM checks compile that file whole (T2.1) instead of splicing `deskLayout` out of `Workspace.kt`.
- 2026-12-04: Submitted-surface hit testing lives in `SurfaceHit.kt` for whole-file JVM checks (T2.1).
- 2026-12-04: Cursor topology publication lives in `WorkspaceCursorPublication.kt`; `WorkspaceRuntime` wires it only (T2.2). During a brief output handoff, keep the existing host lease rather than publishing an empty map.
- 2026-12-04: Pane extent reuse, retained child slots and companion aperture sizing live in `NativePaneReuse.kt`. JVM checks compile that file whole (T2.1); canvas-local aperture math stays one function.
- 2026-12-03: `FocusRect` lives in its own source file so JVM checks compile the shared logical-desktop rectangle directly (T2.1). Keep focus, topology and presentation on that type rather than redefining it in checks.
- 2026-12-03: XR session observation and wake/Full Space coordination live in `WorkspaceSession.kt`; `WorkspaceRuntime` wires those helpers only. Preserve attached native roots across wake; remount only when detached (T2.2).
- 2026-12-03: Curved desktop surfaces track `NativeSurfaceLifecycle` in `MonitorWarp` under the shared T1.4 scheduler.
- 2026-12-03: Retained companion apertures size width/height in canvas coordinates before SceneCore depth scale; world-fit dimensions must not be stored as canvas size.
- 2026-12-03: A submitted cursor pane fully contained in the curved desktop routes through one desktop image projection onto source pixels, including magnifiers, reference, panels and companions. Preserve exact logical screen seams.
- 2026-12-03: Grab-guide and foreground-glow placement live in `GrabGuide.kt`, separate from native rendering. Decoration lift along the view ray without moving the logical held pixel, and stay clear of desktop triangles. JVM checks compile that file whole (T2.1).
- 2026-12-03: A fixed curved magnifier that must move forward to clear the presented desktop keeps its angular footprint. Scale the retained canvas, input and submitted geometry together.
- 2026-12-03: When a physical-cursor owner disappears temporarily, keep a stationary logical point. On the next physical move without that owner, resume from the nearest point on a surviving surface in the logical map, rather than dropping ownership until a later coincidence. When the owner returns with new bounds, clamp to the nearest point in that pane if needed.
- 2026-12-03: Dynamic/gaze-driven viewed-area streaming and the host native detail atlas are retired. Window-based detail patches remain. Foreground depth for apertures must clear the full retained native canvas as well as visible triangle chords. Desktop presented geometry publishes through `SubmittedSurfaces`; grab acquisition stays on the live hit path until a same-frame contact and geometry snapshot exists.
- 2026-12-02: `SubmittedSurfaces` is owned by Compose runtime (`WorkspaceRuntime`) and passed explicitly into panes and the desktop. It must not live on `GrabTracking`, because that type is extracted into the pure-logic JVM gesture harness.
- 2026-12-01: Companion child panes belong to each magnifier. Geometry and input identity key on the magnifier root while capture stays shared, so two magnifiers of the same owner can each show the child. Bounds come from decoded-frame metadata the compositor can crop; child surfaces take the same gated texture-size stage as other panes. Out-of-parent context menus stay deferred.
- 2026-11-29: Records store depth as a diopter fraction of the nearest-to-farthest range, and store lateral position and size divided by that object's layer distance, measured from the eye. A single meter depth cannot do this, because changing the range scales each layer by a different ratio. The palm menu stays at 0.40 m.
- 2026-11-29: Orientation independence is a defining principle, set by the user. Gravity and the world's vertical axis are never a reference, and re-seating uses the head's full orientation, roll included. This supersedes the earlier "heading and pitch without roll" choice, because the app must work reclining or lying down. Layout Align's world-vertical snap is the one known violation, and it is scheduled in T1.5.
- 2026-11-29: The user directed that all placement be origin-relative and preserved outside layout mode (T1.5, now first). The user's choices: the origin re-seats on cold start, every wake and confirmed tracking loss; re-seating follows the head (superseded the same day: full orientation, roll included); old saved slots are discarded; the room-anchor path is removed. The reasons: placement mixed two reference frames, the head pose was saved continuously, several paths created saved objects relative to the head, and slots stored stale world poses. Those causes explain the drift, the uncentered origin after restart or wake, broken slots and the unreliable Reset support.
- 2026-11-27 evening: Native surface creation, retirement and replacement will be serialized app-wide, with at most one surface unpresented at a time (T1.4). This comes before migrating the desktop, because every journaled abort followed a creation burst and panes abort despite the 32 ms interval. The desktop's extra texture-init wait (findings option 2) is deferred until a journaled abort implicates the desktop's own creation. Corner and system-control quads go through the gate.
- 2026-11-27 evening: Authored and derived workspace state get separate types so that saves cannot persist derived poses (T1.5), because the user has reported objects drifting and the convention was unenforced.
- 2026-11-27 evening: Retired surfaces stay undisposed until soak data picks a pooling or delayed-release policy (T1.6). Immediate disposal was a crash route, but the current orphaning grows without bound.
- 2026-11-27 evening: The T1.3 authored-geometry fallbacks will be removed after T1.4. A popup waits for its owner's submitted record.
- 2026-11-27: Control decoders ignore unknown trailing bytes after validated fields, and `MonitorStatus` skips extension tags other than 1. A new field must not make an older peer drop the whole packet. Version stays 1.
- 2026-11-27: The desktop is not migrated onto `NativeSurfaceLifecycle` without user approval and the headset. Enforcing a texture-initialization interval changes cold-start and mode-switch timing, which is accepted behavior.
- 2026-11-27: The native journal records before each native call, logs visibility only on change and summarizes repeated shape submissions once a second. A crash must be attributable without a per-frame log flood.
- 2026-11-27: Added `docs/stability-plan.md`. The crash journal comes before the surface-owner refactor, because the SplitEngine aborts cannot yet be attributed and the refactor needs that evidence. Refactors wait for the in-flight work to land, because they touch the same files. The check harness stays Python plus the Kotlin compiler, because Gradle is offline and JUnit is not cached.
- 2026-11-27: Rewrote this file as the shared architecture entry point and the architect's own handoff, so that feature and review agents stop relying on outdated README and CHANGES behavior.
