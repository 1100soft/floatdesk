# Floatdesk stability and maintainability plan

Written by the architect on 2026-11-27 against `b110e16` plus the uncommitted work in the tree. It turns the priorities in the [architect handoff](architect-handoff.md) into ordered tasks. The [regression requirements](xr-regression-requirements.md) remain the behavior contract, and every task here must preserve them.

## Evidence

- **Native crashes are the main stability risk.** The [crash-route inventory](xr-crash-routes.md) records SplitEngine unknown-material aborts on cold start, wake, child spawn and resize, and custom-mesh setter faults. Each recurrence has been hard to attribute, because nothing records which native operation preceded the abort.
- **Native video lifetime is implemented twice.** Magnifier panes keep their state in loose fields on `MagnifierResources` (`visible`, `hasFrame`, `generation`, `rendered`) inside `WindowMagnifierPanel.kt`. The desktop has its own path in `MonitorWarp.kt`. Curved input (`CurvedMonitorInput.kt`) and corner handles each manage further native entities. The required ordering (detach the producer and input, then retire geometry) is a convention in each place, not an enforced rule.
- **Submitted surface state has no single owner.** Panes publish geometry into `tracking.displayedPanes`. `WorkspaceRuntime.kt` keeps separate readiness maps (`fixedReady`, `popupReady`, `systemReady`, `referenceReady`). The desktop recomputes cutouts from those maps with its own 120 ms throttle in `DesktopScene.kt`.
- **`WorkspaceRuntime.kt` is one composable of about 2,000 lines,** with 115 `remember` sites and 44 effects. Lifecycle, wake, input arbitration and pane bookkeeping are interleaved there.
- **The checks are fragile.** 23 of the 29 JVM check scripts copy production Kotlin by string markers, and some assert on source text. Moving or renaming a declaration can break a check without any behavior change. There is no `src/test` source set, and JUnit is not in the offline Gradle cache.
- **Baseline.** Rust fmt, tests and clippy pass, and so does Python lint and format. JVM: 26 of 27 pass. `jvm-gltf_lifecycle` fails because its stub `Entity` lacks `setEnabled`, and it fails the same way on a clean `b110e16`.
- **The protocol is fragile for extensions.** Some control decoders reject unexpected trailing bytes, so a peer that adds a field can make an older peer drop the packet.
- **Concurrent work is in flight** in `WorkspaceRuntime.kt`, `WindowMagnifierPanel.kt`, `VideoCompositor.kt`, `DeskConnection.kt`, `WindowCapturePool.kt` and host `windows.rs`/`typing.rs`. These are the files most of this plan touches.

## Tasks

Priorities: **P0** blocks everything else. **P1** addresses crash stability. **P2** addresses maintainability and keeps stability from regressing. **P3** can wait. Within a priority, do tasks in the order listed.

| ID | Priority | Task | Done when |
| --- | --- | --- | --- |
| T0.1 | P0 | Green baseline. Add `setEnabled` (and anything else now missing) to the `gltf_lifecycle` stub. | `python3 scripts/verify.py` passes all groups by default. |
| T0.2 | P0 | Land the in-flight work. The user or the owning agents commit the current uncommitted changes after their own verification. Refactors must not start on top of uncommitted changes owned by someone else. | `git status` is clean for the files a task touches, or the user explicitly approves working on top of them. |
| T1.1 | P1 | Native lifecycle journal. See the details below. | Every native create, shape, resize, visibility, producer, collider and dispose call goes through one recorder. A crash report script pulls the crash buffer plus the preceding journal lines for the same PID. |
| T1.2 | P1 | One native video surface owner with an enforced state machine. See the details below. | Panes and the desktop use it, the pure state machine has a JVM check, and an out-of-order transition is refused and logged. |
| T1.3 | P1 | One submitted-surface registry that replaces `displayedPanes` and the readiness maps. See the details below. | Cutouts, hit testing, cursor topology and menu fitting read only published records, and authored-geometry fallbacks are removed. |
| T2.1 | P2 | Robust check harness. | No check depends on a declaration marker or source-text assertion for code it exercises. A missing marker in any remaining legacy check fails with a clear message. |
| T2.2 | P2 | Decompose `WorkspaceRuntime.kt` into a wake and lifecycle coordinator, input arbitration, and the pane registry from T1.3. | `FloatdeskApp` mainly wires components together, no client file exceeds about 1,000 lines, and arbitration has a JVM check. |
| T2.3 | P2 | Scripted headset matrix. | `scripts/headset-matrix.py` runs the adb-automatable scenarios, prompts for the manual ones and writes a dated result file. |
| T2.4 | P2 | Protocol forward compatibility. Decoders in Rust and `net/Protocol.kt` ignore unknown trailing bytes after the fields they know, while still validating known fields. | Tests cover old-to-new and new-to-old decoding for each extended packet kind. |
| T1.4 | P1 | Serialize native surface transactions app-wide. See the details below. Added by the architect review on 2026-11-27. | At most one surface is between allocation and presentation at a time, across panes and the desktop. Ten consecutive Reset support presses and three Mountlet child open/close cycles run without an abort on the headset. |
| T1.5 | P1, first | Origin-relative layout model. Every object, including the desktop, is stored relative to the origin frame, and the origin is re-seated in front of the viewer on start, wake and tracking loss. This replaces the earlier "authored versus derived" task. See the details below. Revised on 2026-11-29. | The JVM invariants listed below pass. On the headset, restart, three wakes, a low-light tracking loss and a slot restore all leave every object in the same place relative to the origin, with the origin in front of the wearer. Reset support gives the same result from any head position. |
| T1.6 | P1 | Measure, then bound, retired native surfaces. Retired surfaces are unparented and never disposed, so they accumulate. See the details below. Added on 2026-11-27. | The journal reports live and retired surface counts. A one-hour soak shows a bounded count after the chosen pooling or delayed-release policy. |
| T3.1 | P3 | Extract X11 window grouping into a pure policy over a window-property snapshot, with one fixture test per named exception. Wait until the in-flight `windows.rs` work lands. | Thunderbird Compose, Brave popup, detached ChatGPT, separated modal child and standalone password-manager fixtures pass. |
| T3.2 | P3 | Soak summary. Log native allocation counts, FPS, CPU, memory and thermal state once a minute, and have the matrix script summarize them. | A one-hour run produces a trend table. |
| T3.3 | P3 | Readability. Wrap very long lines (some exceed 700 characters) only in code you extract or rewrite. Do not reformat the whole repository. | Extracted files read cleanly, with no unrelated churn. |
| T3.4 | P3 | Move history notes into `docs/history/` and keep the README user-facing. | Links in `AGENTS.md`, the handoff and the README still resolve. |

### T1.1 Native lifecycle journal

A native abort kills the process before Java can report anything, so the evidence has to be in logcat already. Create one recorder, for example `NativeJournal` with log tag `FloatdeskNative`, and route every native operation through it:
- surface create and dispose
- shape or canvas replacement
- texture size change
- `setEnabled`
- decoder surface attach and detach
- collider attach, detach and dispose
- glTF model load and release

Each line carries uptime in ms, PID, thread, pane key, X11 owner and child IDs, native surface generation, projection mode and the operation.

Log lifecycle operations every time. Log shape submissions only when the canvas or vertex count changes, and log ordinary shape updates as a one-line count summary at most once a second. Keep an in-memory ring of about 512 events for the diagnostics overlay.

Add `scripts/xr-crash-report.py`. It runs `adb logcat -b crash` and the `FloatdeskNative` lines for the crashed PID, then writes a bounded report into `.agent-artifacts/`. It must not leave recurring capture dumps behind.

### T1.2 Native video surface owner

Introduce one owner, for example `NativeVideoSurface`, for each video surface. It holds the SceneCore entity, the retained canvas, the producer attachment and the collider. A platform-free state machine enforces this order:

Allocating → TextureInit → Attached → Presented ↔ Hidden → Retiring → Disposed

Rules the state machine must enforce:
- Shape and size mutations go through `DeskConnection.tryNativeMeshUpdate`.
- Retiring detaches the producer and input before geometry is released.
- Hide and show reuse the same native resources.
- Only a material size increase, an authored resize or a projection change allocates a new canvas.

SceneCore calls go through a narrow interface so a JVM check can substitute it. Migrate in separate changes, each followed by a headset check: magnifier and companion panes, then curved input, then the desktop path in `MonitorWarp`.

### T1.3 Submitted-surface registry

Introduce one record, for example `SubmittedSurface`, with these fields:
- pane key, owner ID and child ID
- surface generation and frame generation
- submitted outline or geometry, visible aperture and source rectangle
- projection mode
- whether opaque content has been presented

Only the surface owner publishes and withdraws a record. It publishes after first presentation and withdraws on hide, Reset, resize and mode change. Consumers read the registry and never authored placement.

**First migration step.** Desktop cutouts now consume the submitted-pane registry. Surface owners publish the geometry of presented video and withdraw it on hide, capture loss or restart. Cursor topology now reads submitted geometry for magnifiers, companion panes, shell panels and the reference. For captured panes, the source rectangle is published with the timestamp of the successful compositor swap. Cursor topology, hand input and cursor markers use that rectangle. Gaze hit testing, companion placement and magnifier toolbar placement read submitted pane geometry. A companion waits for its parent’s submission. The desktop and desktop reference still use their existing desktop mapping. Authored geometry remains for layout edits and constructing the initial native pane request. The registry is owned by Compose runtime and passed explicitly; it must not live on `GrabTracking`, which the JVM gesture harness extracts as pure logic (`0953b70`). The wearer confirmed the rest of the Mountlet registry check worked and reported hand cursor wobble and the real cursor glow appearing behind Files. Hand hover now converts to content coordinates on the submitted hit surface. The shared glow clearance checks all submitted panes crossing its sightline. The next wearer trace showed consistent child ownership and correct physical clearance even where the glow disappeared. The shared compositor now draws the real cursor glow on the owning video, avoiding SceneCore transparency ordering. The physical-mouse wobble remains unverified.

Reference-pane hand hover and the window drag proxy now resolve through the live reference submission. The wearer confirmed the drag preview stays in front of the reference in both projection modes after applying the shared foreground fit. The placement callback still seeds subsequent native requests and stores explicit layout edits. The desktop owner now publishes its presented surface pose, extent and mesh as one record. Hand Mouse and the desktop window toolbar use this geometry. The wearer checked curved desktop Hand Mouse and toolbar alignment. Desktop gaze and the depth comparison that arbitrates gaze between the desktop and support panes now use the presented geometry as well. The wearer reported the gaze check appeared to work. Desktop contact points for the snap grid, toolbar gaze rays and hand aiming beams now use that same geometry. The toolbar and snap grid share a fit against overlapping presented support panes, which the wearer confirmed made the blocked controls usable. The attempted two-hand preview and acquisition migration was reverted after the wearer reported a regression. Native logs captured paired DOWN events followed by the one-hand desktop path. A published desktop record is a snapshot from the render loop, while native input validates a contact against the live hit surface. The wearer confirmed the rollback restored prior grabbing behavior and asked to continue. Jumping rays, unintended release and unreliable acquisition are recorded in [the deferred gesture issues](gesture-issues.md). Any future migration of grab acquisition needs a contact and geometry snapshot from the same native frame. The desktop cursor overlay now sizes its indicator from the submitted extent and contact distance. The remaining desktop consumers include:

- The idle desktop two-hand guide now draws from the submitted pose, dimensions and mesh together. The held guide still uses the active manipulation geometry. Any future change to that path or grab acquisition requires same-frame native contact and geometry. Review any remaining focus-preview geometry separately.
- The wearer confirmed gaze focus and gaze-opened menus work. The Dynamic Viewed Detail feature was retired at the wearer’s request. Window focus framing and toolbar placement now use the source mapping of the last presented desktop frame. The wearer confirmed smooth screen crossings and correct focus framing with the latest spacing. Focus replies now map their host region through the desktop registry, the same source used by the desktop cursor and toolbar. Direct decoding retains its configured mapping because it has no compositor frame metadata.
- Foreground clearance and both sides of desktop cutout calculation now use submitted geometry. Cutout refresh stays paced. Native geometry construction, layout edit proposals and resize intent continue to use authored state.

- The wearer reported position-dependent desktop physical-mouse indicator loss. Distinguishing the host's own X11 mirror warps from external warps removed the persistent invisible positions in the wearer check. Brief flicker while moving remained. The host now drains queued XI2 motion after QueryPointer so root changes already reflected in the reply are less likely to be mistaken for external warps. The wearer confirmed that the remaining flicker stopped after the XI2 polling change.

On 3 December the wearer confirmed that short Mountlet Files children render in front after the shared depth fit was bounded by the parent's full native canvas as well as the visible aperture's triangle chords. The fit retains the angular footprint. See the [architect review note](architect-handoff.md#foreground-ordering-from-submitted-geometry).

**Submitted-geometry audit, 11 December.** Focus outlines read the presented reference mapping. Window focus replies read the desktop submission, with a configured mapping only for the direct decoder, which has no compositor frame metadata. Desktop cutouts read the presented desktop and opaque pane records. The JVM focus check now drives that registry through pending, decorative, presented and withdrawn states and checks the resulting masks.

The remaining exceptions are native desktop manipulation and pane edit previews. Desktop two-hand acquisition uses native contacts and the input mesh and freezes the active manipulation geometry. Its replacement needs a contact and geometry snapshot from the same native frame. The wearer reported failed acquisition and early release in both projection modes and asked to revisit the gesture later. Pane editing uses pending geometry for the placement proposal passed to the layout editor. Opaque pane publication and desktop cutouts stay on the presented geometry. The initial desktop attach also needs authored geometry before any native surface has presented.

### T1.4 Serialized native surface transactions

All journaled SplitEngine aborts so far followed a burst of surface creation. They hit 200 to 300 ms after a new curved surface was created and its producer attached, before it presented. One Reset support press retired four support surfaces in one frame and recreated them about 1.4 times larger, and the abort came during that rebuild. A child pane aborted 210 ms after creation. A Filament command-buffer overflow followed a session with many child-pane creations. Panes already wait 32 ms for texture initialization, so that interval alone does not make creation safe.

Required design:
- A single scheduler owns native surface creation, retirement and canvas replacement for every pane and the desktop. It can extend `DeskConnection.tryNativeMeshUpdate` or sit beside it.
- At most one surface may be in Allocating, TextureInit or Attached-but-not-presented at a time. The next transaction starts only after the previous one presents, or after a timeout, and a settle interval. Both values are named constants that the journal records.
- A batch such as Reset support, a mode switch or wake queues one transaction per surface. It must not retire or create several surfaces in the same frame.
- Corner and system-control `Quad` shape replacements also go through the gate. Pose updates stay ungated.
- Bound the large mesh bytes submitted per frame through the gate, because of the Filament overflow.

Panes appearing one after another is an accepted timing change. It replaces a crash, and the regression requirements already ask for paced creation. The journal must show the queue (`op=queued`, `op=started`, `op=settled`) so a later abort can be correlated.

**Partial implementation, 2026-11-30.** Pane replacements acquire a shared ticket before retiring the old canvas. The next pane waits for presentation or a 1,500 ms timeout, plus a 300 ms settle interval. The Galaxy XR journal showed four startup pane allocations presenting in sequence. Curved desktop creation now shares the ticket and releases it only after the compositor presents to that output, a timeout, or cancellation. In the 30 November headset matrix, cold start and doze/wake passed in process 15091. The journal showed the desktop’s presentation before the reference pane acquired the next ticket. Corner handles and system-control frames now use the shared mesh gate for quad creation and shape changes. A deferred update keeps its prior shape and bounds until a later submission succeeds. The shared gate now caps each paced video mesh submission at 1 MiB of native upload buffers. The JVM checks cover rejection, pacing and retry. The budget build installed and attached the desktop, but the headset did not report an active XR scene during the automated wake run. Desktop retirement and wearer stress verification remain pending.

**Headset follow-up, 2026-11-30.** Long standby left a gray rectangle. Three fresh launches then aborted in SplitEngine while panes were appearing. The native journal had rotated, so the triggering operations remain unknown. Wake readiness now logs activity, XR session and spatial capability state. The wearer also reported more cooling pauses. Android reported severe thermal status during inspection, and the retained trace could not establish pause frequency. Enlarged curved objects obscured their resize handles. The handle projection and apparent-size checks pass, with wearer visibility and grabbing still to verify. See the [crash-route inventory](xr-crash-routes.md#gray-reopen-and-repeat-aborts-30-november-2026-evening).

The startup journal also showed an adaptive desktop texture resize during a pane’s settle interval. The desktop now waits for the common scheduler to be idle before changing its adaptive texture target and refreshing the decoder output. It then uses the current requested resolution. Ordinary desktop mesh submissions also wait for scheduler idle, keeping the last submitted geometry until the next attempt. The cold-start matrix reproduced the same abort with no adaptive resize before the failure. The [new journal](xr-crash-routes.md#startup-after-deferring-adaptive-desktop-texture-resize-30-november-2026-evening) narrows the sequence to the period between fixed magnifier producer attach and first presentation.

A later journal exposed source rebinding before first presentation outside a transaction. A cancelled first source released its lease while the pane retained the canvas. A second source reused it before the settle interval expired, and the scheduler was then free to admit desktop work while the new producer still had no frame. An unpresented retained canvas now reacquires a presentation ticket before binding a replacement source. Already presented canvases continue to reuse the existing path. The updated APK passed cold start (PID 5950) and stayed up for a further 25 seconds. The journal shows the adaptive desktop resize waited out a pane’s full settle interval. This launch exercised rebinding after presentation. The JVM check covers the ticket decision for rebinding before presentation, and a headset observation of that exact sequence is pending.

Curved desktop teardown now detaches the previous producer and input, hides the canvas, and queues its unparenting on the shared scheduler. The retirement takes one ticket plus the existing settle interval. Pending retirements run before new allocations. Magnifier and companion cleanup on disposal or error now also queues video unparenting after detaching input and the producer. A replacement already holding a ticket retires inline. The canvas and collider follow the pane retention policy, so teardown does not dispose material that SceneCore may still hold. Desktop and pane retirement counts remain part of T1.6. The installed build passed automated cold start and doze/wake in PID 9264. The root remained active, so that run did not exercise queued desktop retirement or full standby.

The next wearer run captured a successful Restore and a Reset support abort after two replacement magnifiers presented. Two fresh processes then aborted around pane startup. Curved pane creation and resizing the native texture now take separate gated submissions under the same ticket, with a frame interval before resizing and the existing settle before collider and producer attachment. The texture dimensions and child backing policy are preserved. The [Reset support journal](xr-crash-routes.md#reset-support-after-restore-with-layout-context) does not establish that the texture mutation caused the crash. The updated APK passed a cold start and a further 20-second observation (PID 23100). The native journal confirms the separate creation and texture stages. The wearer reported that Reset support appears to have stopped crashing after this build. This is a positive result, with the full consecutive-press stress run still unverified. The wearer authorized work on the missing Mountlet child next.

### T1.5 Origin-relative layout model

**11 December tracking recovery update.** Cold start and wake still use the saved seat. A confirmed discontinuity during active use carries the origin from the last reliable head frame into the recovered head frame. This preserves the user's previous view of the workspace, including peripheral placements and roll.

The user decided this on 2026-11-29: every object's position and scale is defined relative to the origin and its frame, and preserved through every event outside layout mode, including restarts, wakes, tracking loss and loading a saved layout.

**Why the current code cannot meet this.**
- **Mixed reference frames.** The desktop, the origin, `desktopHome`, `cursorMapReference` and the control panel are absolute poses in the scene root. Fixed magnifiers, shell panels and the reference are stored relative to the origin and divided by `unitsPerMeter` (`saveFixedMagnifier`, `rebaseSupportingPlacement`).
- **The head pose is saved continuously.** `store.viewerReference` is set to the current head pose on every tracked frame (`WorkspaceRuntime.kt`, the tracking loop), and `WorkspaceStore.save` writes it out.
  - On cold start, wake and XR origin change, `restoreViewer` rebuilds the arrangement relative to the head pose at the last save, which is often the moment the headset came off.
  - Cold start then calls `centerDesktop`, which moves the whole arrangement so that the desktop, not the origin, lands in front of the head. Wake does not re-center at all.
  - `TrackingRecovery` applies the same head-relative rebuild after discontinuities, which low light triggers falsely.
- **Head-relative creation that gets saved.**
  - A shell panel whose key (`panel:<output>:<edge>`, derived from live geometry) has no record is placed relative to the head and saved at once.
  - Non-panel system windows use an unsaved, head-relative cache (`systemPlacements`).
  - The reference pane defaults to a head-relative position.
- **Saved layouts and history store absolute root poses,** including where the origin was in the world. `rebaseLayoutHistory` applies `restoreViewer` but not the `centerDesktop` and repair steps that are applied to the live workspace. So each cold start shifts the slots away from the workspace.
- **Reset support is unreliable.**
  - It seats only panes currently `shown`.
  - It places and sizes them relative to the live head position (`seatSupportObjects(view, ...)`).
  - Panes on a retained canvas ignore the new size, and a size large enough to replace the canvas reaches the T1.4 crash route.
- **Derived state persists in authored records** (`viewCenterU`/`viewCenterV` in `MonitorPlacement`, and the default-size refit in Reset desktop), and about 25 `store.save` sites, including `ON_PAUSE`/`ON_STOP`, write whatever is in memory.

**Target model.**
- **Origin frame.** At run time the origin has a world pose, but that pose is never persisted. Persisted state is the layout in the origin frame plus settings.
- **Records.** Every object (desktop screens, fixed magnifiers, shell panels, the reference and the control panel) is one record: an ID, a pose relative to the origin, and a size. The pose and size are unitless, as defined under "Depth normalization" below. `unitsPerMeter` is the tracking-space scale and is applied only at the scene boundary. Only layout edits and the explicit creation of a new object write records.
- **Seat.** One persisted pose: where the viewer sits relative to the origin, in the same unitless frame. By default the origin is straight ahead along the viewer's line of sight at the farthest viewing distance (`u = 1`), with the origin's axes matching the head's. Moving the origin in layout mode rebases the records and the seat so that nothing moves in the world, which keeps the existing `rebaseLayoutOrigin` semantics and extends them to the desktop.
- **Re-seat.** One function, `seatOrigin(head)`, sets the origin's world pose so that the seat coincides with the head. It uses the head's full orientation, including roll, and never references gravity or the world's vertical axis (user decision, 2026-11-29; see "Orientation independence" below). It runs on:
  - the first reliable head pose after a cold start
  - every wake
  - every XR activity-origin change
  - Reset desktop, with the additional angular centering described below

  Each run is logged with its trigger. Nothing else moves the origin outside layout mode except Follow, whose runtime origin pose is never saved.
- **Derived state.** Facing rotation, spherical projection, focus framing and view center, aperture fit, follow and layout preview are computed each frame from the records, the origin pose and the head. They are never written to a record.
- **Transient windows.** Menus, previews and child panes are placed relative to their owner's rendered pane and never saved. A shell panel without a record gets a default seat in the origin frame, never relative to the head. That creation is the only automatic record write. Panel keys must not fall back to a different key while output information is briefly missing.
- **Saved layouts and history.** Each slot or entry stores the records and the seat only. Restoring one replaces the records and leaves the origin's world pose unchanged, so nothing needs rebasing. Remove `restoreViewer`, `rebaseLayoutHistory`, the per-frame `viewerReference` update, the startup `centerDesktop` and the room-anchor path (`AnchorController`, `anchorUuid`), which the user dropped on 2026-11-29.
- **Reset support.** It computes default seats around the desktop from the seat pose, not the live head, for every support record whether shown or hidden, and commits them as records. Panes then re-derive their geometry from the changed records. A size change that needs a new canvas goes through the T1.4 scheduler.
- **Reset desktop.** It moves the authored seat to the current eye and rotates the arrangement about that point until the origin is on the forward ray. The same rotation carries the desktop, support panes and projected layout reference. Preserve their authored sizes and radial distances. Clear desktop focus framing. Restoring the default desktop size becomes an explicit layout action.
- **Depth normalization** (user direction, 2026-11-29). Records cannot store meters. The viewing-distance setting is a range, nearest and farthest, and `ViewLayers` spaces the desktop, magnifiers, panels and diagnostics evenly in diopters between them. Changing the range must redistribute every object across the new range while keeping its direction from the eye and its apparent size. One shared depth cannot do that: stretching the default 0.90–1.20 m range to a 2.00 m farthest distance leaves the nearest layer at 0.90 m (ratio 1), moves the magnifier layer from 1.11 m to 1.53 m (ratio 1.38) and the desktop from 1.20 m to 2.00 m (ratio 1.67).
  - Depth is a unitless diopter fraction `u`, 0 at the nearest distance and 1 at the farthest. The policy layers are the fixed values 0, 0.25, 0.5, 0.75 and 1. Resolve with the existing layer formula: `d = 1 / (1/nearest + u * (1/farthest - 1/nearest))`.
  - Lateral position and size use that object's own `d`, measured from the eye: `offset = (position - eye) / d` and `size / d`. Rendering is `eye + offset * d'` and `size * d'`. Dividing by the object's own distance instead would collapse every object on a ray to the same vector and drop its layer.
  - The seat's offset from the origin uses the same fraction of the farthest distance. The palm menu stays at its fixed 0.40 m, because that distance is arm's length and is not a layer.
- **Placement journal.** Every record write and every re-seat logs one line under tag `FloatdeskLayout`: the reason, the trigger, the record ID and the before and after values. It uses the same bounded approach as `NativeJournal`.

**Orientation independence.** This is a defining principle of the app (user direction, 2026-11-29). The wearer may be upright, reclining, lying on their back or side, or in any other posture, and may change posture between sessions. No placement, layout or orientation code may use gravity, the world's vertical axis or the tracking space's axes as a reference. "Horizontal", "vertical", "up" and "level" always mean the origin frame's axes, or the head's axes for head-relative UI.

Layout Align and Auto use the same tangent-plane orientation in `LayoutAdjustment.kt`. The projected vertical comes from the origin’s axes. Auto then packs the projected bounds.

Audit every `(0,1,0)` or `rotateVector(..., 0f, 1f, 0f)` in placement code as part of T1.5. The uses reviewed so far are local or arbitrary bases and do not depend on gravity:
- mesh-local tangents in `MonitorMesh`
- head-local HUD patches in `ViewedRegion`
- hand-derived scroll axes in `MouseGestures`
- the fallback basis in `foregroundCutout`
- `facingMagnifierRotation`, which takes "up" from the origin rotation

**Migration.** Bump `schema_version` to 2. Convert the live workspace once: express the desktop and control panel relative to the saved `layout_origin`, keep the support records as they are, convert both to the unitless depth frame above, and use the default seat. Ignore `viewer_reference`, `reference_units_per_meter` and `anchor_uuid` from then on. Move `saved-layouts.json` and `layout-history.json` aside as `*.v1.json` and do not load them (user decision, 2026-11-29: discard the old slots). Keep every other saved key and default.

**Implementation status, 2026-11-29.** The live workspace has a schema 2 record codec and a v1 migration. The runtime still reads placement through its existing pose types, so the file carries the legacy pose fields during the transition. The focused JVM check covers migration from a rotated origin, tracking-unit conversion and apparent-size and direction invariants for the three range changes. The default verification suite passed 34 of 34, Android build and lint passed, and a standalone JVM test using Android’s JSON implementation verified a one-time migration and exact record serialization. Manual origin moves and Reset origin now rebase the seat with the authored objects, with a JVM check for preserved scene poses across translation and rotation. Reset desktop uses a common eye-centered rotation for the layout and its projected reference. Align and Auto share the origin-relative tangent orientation. Launch, wake, XR origin changes and confirmed tracking recovery now re-seat from the saved seat and the full head pose. The JVM check covers pitched, rolled and straight-up heads, including a change in tracking units. The Galaxy XR matrix passed a cold start and three doze/wake cycles, with re-seating logged on device. The wearer confirmed launch and wake repositioning. Full sleep and low-light recovery remain unverified. Slots and undo/redo now store origin-relative records and the seat. Restoring either leaves the current origin in place. The headset archived both legacy layout files and started a schema 2 history. Host round-trip checks verified restoring slots and undo/redo across a tracking-space change. Wearer slot restore remains unverified.

**Implementation status, 2026-11-30.** Reset support uses the authored seat and includes hidden objects. Repeated resets preserve the same records in both projection modes. The room-anchor action and permission are removed. The live workspace stores origin-relative placement and no tracked root pose or viewer pose. On cold launch, it reconstructs the cursor reference from the seat. An existing headset workspace was migrated in place. All 34 default checks and Android build and lint passed. The device attached the desktop after migration, but the wake run did not observe an active XR scene or pane presentation. Wearer verification is pending. Desktop focus is now transient. Undo, Redo, slot restore and Reset use authored placement, and a persisted focused desktop can be repaired from the current compatible history entry. Reset support packs current shell panels separately from panels saved for disconnected outputs. Undo and Redo ignore scene-coordinate rounding, skip equivalent history entries and restore an edited origin frame around the current world seat. Slot restore keeps the current origin. Retained curved panes follow the authored sightline after restore. Origin drag rotates its frame around the captured eye, and rebasing the frame preserves the authored orientation of curved panes. The grip draws from the last reliable viewer pose during short dropouts. The viewing-distance setting now resolves each record at its own diopter layer while keeping the authored eye fixed. The JVM check exercises nearest-only, farthest-only and combined changes, including desktop focus and changing back to the original range. The wearer confirmed the viewing-distance setting works.

**JVM invariants.**
- Save, then load, gives identical records.
- A cold start, wake, origin change or tracking-loss sequence leaves records unchanged and moves every rendered object by one rigid transform.
- Re-seat puts the seat exactly at the head pose. This holds for an upright head, a head pitched 60°, a head rolled 90° (lying on one side) and a head facing straight up (lying on the back), and the rendered layout relative to the head is identical in all four.
- A session that ends upright and starts lying down shows every object at the same place relative to the head.
- Align, Face, Snap, Auto and Reset support give the same records whatever the world orientation of the origin.
- Restoring a slot leaves the origin's world pose unchanged.
- Focus, fit and follow leave records unchanged.
- Reset support gives the same records from two different head poses, and includes hidden objects.
- A shell panel with a missing output name does not create a record relative to the head.
- Changing nearest, farthest, or both leaves every record's `u` and eye-relative offset unchanged. Resolved directions from the eye and apparent sizes match the previous range. The nearest-only, farthest-only and proportional cases are all covered. The palm menu stays at 0.40 m.

**Headset verification.**
- Cold start and three wakes: each time, the origin is in front of the wearer and the 2D map is unchanged.
- End a session sitting upright, then start one reclined and one lying on one side: the arrangement appears in front of the wearer each time, aligned to the head.
- Briefly covering the tracking cameras: no object moves relative to the others.
- Save, move objects, then restore a slot: the layout returns around the current origin.
- Ten Reset support presses from different head positions: identical results.
- Change the nearest distance, the farthest distance, and both: every object keeps its direction from the eye and its apparent size, and the layers stay in order. The palm menu stays at arm's length.

### T1.6 Retired native surfaces

`MagnifierResources.detachSurface` retires a surface by detaching it and unparenting it, then drops the reference without `dispose()`. Disposing while SceneCore may still hold the material was a crash route, so this is deliberate. But every child canvas growth and pane close leaves a native surface behind. First add live and retired counts to the journal and the T3.2 soak summary. Then choose a policy using the soak data, either a reuse pool keyed by canvas size and projection, or a delayed `dispose()` through the T1.4 scheduler after several presented frames. Do not dispose immediately.

## Architect review, 2026-11-27 (evening)

Reviewed `40c5078`, `e7b6dd1` and the uncommitted work. `python3 scripts/verify.py` passes 34 of 34 on the current tree.

**Follows the architecture:**
- `NativeJournal` records before each native call, keeps slot, X11 IDs and generation separate in `NativeTag`, and stays bounded. It has already attributed four crashes.
- `NativeSurfaceLifecycle` matches the T1.2 design: platform-free, refusals journaled, and `retire()` ordered as producer, then input, then geometry.
- In `WindowMagnifierPanel`, the `check(...)` calls around lifecycle requests throw inside the pane coroutine. Its `catch(e:Exception)` closes the pane and reports an error, so a refusal ends that pane attempt rather than the process. This is acceptable. New code should prefer an explicit early return with the refusal already journaled.
- The tolerant protocol decoders and the `decode_layout` bounds fix are correct and tested.
- Grouping exceptions (Thunderbird Compose, Brave popups, Blender secondary windows, far children) are each a pure link function in `windows.rs` with its own test. That already has the shape T3.1 asked for. T3.1 now only needs a single ordered policy entry point.
- `FarChildGap` (client) and `FAR_CHILD_GAP` (host) are the same rule in two languages. They must change together.

**Decisions on the findings file:**
- **Desktop timing (T1.2 steps 2 and 3).** Neither option yet. Panes abort despite the 32 ms interval, so adding it to the desktop (option 2) is unlikely to help, and option 1 adds no protection. Do T1.4 first, with the desktop's curved creation in the same scheduler. Then migrate the desktop onto `NativeSurfaceLifecycle`, keeping its texture-size-then-producer order as an explicit desktop allocation step. Revisit option 2 only if a journaled cold-start or mode-switch abort shows the desktop's own creation as the last operation.
- **Quads outside the gate.** They go through the gate, as part of T1.4.
- **T1.3 authored fallbacks.** Approved in principle by the submitted-geometry contract. A popup on an owner that has not presented waits for the owner's record. Do it after T1.4, so the first-frame change is observed on a stable build.
- **`MonitorSystemControls.close()` generation order.** Fix it so the dispose line carries the generation it disposes. This is a one-line change, and it makes create and dispose pairs matchable.

**Open issues the user deferred:** these are not plan tasks. Do not fix them without the user's direction.
- Screens 3 and 4 retain old content until new content actively renders. The wearer identified this as a recurrence of an earlier fix. The host still sends its paced follow-up frame after isolated damage and masks pixels outside the active screens. The reported issue is inside active outputs. Compare XRandR root capture, host damage and encoded frame counters, and headset decoder and compositor timestamps for the same disappearing window before choosing a fix. The wearer requested deferral if there was no quick fix.
- Workspace’s screen picker still showed only screen 2 after the named-output and Trash update. The host had four active outputs in XRandR after disabling the overlapping `Virtual-1-4`. The open issue is the headset picker contents. A future investigation should compare the displayed picker rows with the same session’s Workspace status and MonitorStatus payloads. The wearer asked to record this and move on.
- Desktop reference window dragging should highlight the active snap target area during a drag and suppress highlights on other windows.
- Add a desktop reference object menu patterned on the magnifier object menu. Include Reset desktop size and a choice of which snap grid window dragging uses.
- On 2026-12-10 the wearer reported that Fist to follow still activates while Hands off is enabled. Hands off should also suppress Fist to follow. Verify toggling it during an active fist and re-enabling it.
- VRoid Studio’s file location dropdown in its file dialog rendered on the desktop and was missing from the magnifier. Investigate the nested window’s ownership, host capture regions, decoded crop metadata and pane presentation for the same frame.
- The headset sometimes reports no packets for several minutes while Wi-Fi remains connected and the host process is running. The client receiver or decoder is a hypothesis. Correlate host send counters, client packet reception, decoder output and compositor presentation during an outage before attributing the failure.
- Focus-dependent physical mouse speed is feasible using the app’s cursor router, which already multiplies physical deltas by a published scale. The current logical-pixel map publishes unity. Keep unity at default scale and derive gain from the presented desktop’s focus magnification relative to its unfocused scale. At 2× linear magnification (one quarter of the area), use 0.5× gain. Preserve pane transfers, logical cursor position and the laptop’s configured baseline. Evaluate how to apply the gain without changing support-pane speed or topology. This follows the stability plan.
- On 2026-12-02 the wearer reported that the physical mouse indicator sometimes disappears and the physical pointer stays confined to the desktop. Aiming Hand Mouse at a support object consistently restores it. The latest occurrence followed headset wake. The trigger is unconfirmed and investigation is deferred at the wearer’s request.
- The wearer authorized work on Mountlet’s missing child after the stability checkpoint. The first change publishes companion bounds from the compositor’s decoded-frame metadata instead of queued packets. The exact-size crop check still protects input geometry. The wearer confirmed Mountlet Files presented in one magnifier. Child assignment and input identity now belong to each magnifier, so the same child can appear beside both copies of Mountlet while sharing the capture. The wearer confirmed the two-magnifier build works on 2026-12-01. The wearer also confirmed child focus and gaze blocking. The formal three-cycle stress run remains open. Out-of-parent context-menu behavior remains deferred. On 2026-12-01, a temporary host probe confirmed that the live Mountlet Files window had an explicit transient parent and was returned by both the managed-window catalogue and the owner’s capture-region selector at 540 × 254. A later wearer test confirmed that the main window presented and the headset allocated and attached the Mountlet Files pane. Resizing produced exact-size crop mismatches, and the pane also timed out at its settled size. The next build logs once per attachment when a child crop matches and once per mirror if EGL reports a placeholder output size. The wearer trace confirmed a matched crop followed by a 1 × 1 output on the same surface. Child surfaces now use staged backing initialization under their existing transaction ticket, before collider and producer attachment. Trace: `.agent-artifacts/native-repro/mountlet-20261201-pid2086.log`.
- Blender Preferences has no title bar in its capture.
- The vertical panel is the wrong size after the first Reset support press. Its crash half is T1.4.
- Two-hand layout grab sticks.
- Desktop scaling should let the wearer freely grow or shrink the authored desktop region and use that size as the Reset and Focus target. Deferred at the wearer’s request. The existing desktop corner handles also failed to show during the wearer check. They are intended to appear in Layout when the desktop is aimed at. In curved mode the handle parent is the flat surface, which the curved presentation disables. This is a likely cause of the missing handles. The wearer confirmed the other handles and the centered warning panel looked OK.

On 2026-12-02 the wearer confirmed that the Bitwarden passkey picker appeared as a companion pane. The live X11 trace identified Brave’s Bitwarden extension ID, the popup role, no WM_TRANSIENT_FOR, and the expected upper-right anchor. The wearer also saw a picker remain on the desktop after selection and closed it through the headset window menu. Floatdesk’s inferred relationship exists in capture metadata only. Gaze focus and magnification can change focus and stacking on the host, but the trace did not establish that either prevented the picker from closing. Both observed picker XIDs were gone by follow-up. No popup lifecycle behavior was changed. The wearer also confirmed that a detached child now stays visible in front of the larger curved magnifier.

**Revised order** (updated on 2026-11-29): T1.5 (origin-relative layout model), T1.4, T1.6 (measurement only), T1.3, T1.2 steps 2 and 3, T2.1/T2.2, then P3. T1.5 goes first at the user's priority, and because it removes most Reset support presses and the surface replacements they trigger. T1.4 remains P1 because child-pane creation also aborts.

## Non-goals

Do not migrate the engine or language, retune gestures, reformat the repository, reintroduce removed features, or change accepted visuals, input behavior or stream quality as part of this plan.

## Implementation prompt

Give the implementing agent the following prompt.

```text
You are implementing the Floatdesk stability and maintainability plan in
/home/eh930/project/apps/floatdesk. Read AGENTS.md first, then
docs/stability-plan.md, docs/xr-regression-requirements.md,
docs/architect-handoff.md and docs/xr-crash-routes.md. The regression
requirements are the behavior contract; nothing in this work may change
accepted visuals, input behavior or stream quality.

T0.1, T0.2, T1.1, T1.2 step 1, T2.3 and T2.4 are done. Follow the revised
order in the "Architect review" section of docs/stability-plan.md: T1.5
(origin-relative layout model), T1.4, T1.6 (measurement only), T1.3, T1.2
steps 2 and 3, T2.1/T2.2, then P3. T1.5 is large: land it in steps
(records and migration, re-seat, slots and history, Reset support, Align in
the origin frame, removal of the old viewer and anchor paths), each with its
JVM invariants. Orientation independence is a defining principle: never use
gravity or the world's vertical axis, and re-seat from the head's full
orientation, roll included. Test re-seating with the head pitched, rolled
90 degrees and facing straight up. Records are unitless: depth is a diopter
fraction of the nearest-to-farthest range, and lateral position and size are
divided by that object's layer distance from the eye. A range change must
keep direction and apparent size, and the palm menu stays at 0.40 m.
Do one task, or one migration step, per change. Do not start the next task
until the current one passes its checks and you have reported it. Do not work
on the issues the user deferred (listed in that section) unless asked.

Before each task:
- Run `git status` and `git log --oneline -5`. Other agents work in this tree.
  If a file you need has uncommitted changes you did not make, do not edit or
  commit it. Stop and ask the user whether that work has landed (task T0.2).
- Read the owning modules named in the architect handoff's ownership table and
  the relevant JVM checks under client/android-xr/checks/. Many checks copy
  production code by string markers, so run them after moving or renaming code.

Constraints:
- Behavior-preserving refactors only, unless the task says otherwise.
- Every native mesh or shape submission goes through
  DeskConnection.tryNativeMeshUpdate. Never dispose or replace a surface,
  material or collider while a producer, collider or the renderer can still
  reference it. Detach the producer and input first.
- Keep pure logic free of Android and SceneCore imports so a JVM check can
  compile it whole. Put SceneCore calls behind narrow interfaces.
- Keep persisted JSON keys and protocol fields backward compatible.
- Do not retune gesture constants, reformat unrelated code, or reintroduce
  removed features (Eye Mouse, floating magnifiers, per-output streams).
- Match the surrounding code style. Comments only state constraints the code
  cannot show.
- Gradle runs offline and JUnit is not cached. Extend the existing Python and
  Kotlin compiler check harness unless the user approves adding dependencies.
- Journal every new native operation through NativeJournal before the call.
  New native creation, retirement or canvas replacement goes through the
  T1.4 scheduler once it exists.
- Never run `adb logcat -c`; it destroys crash evidence. Read crashes with
  scripts/xr-crash-report.py. Never use `git stash` in this shared tree.
- Run the Android build with GRADLE_USER_HOME=$HOME/.gradle outside the
  sandbox, and the integration group outside the sandbox.

Verification for every change:
- `python3 scripts/verify.py` must pass. Add `--group android` when you change
  client code, and `--group integration` when you change host code.
- Add or update a focused JVM check for each invariant you introduce.
- Anything involving composition, depth, hit areas, native lifetime or wake
  needs a headset observation. Use ~/Android/Sdk/platform-tools/adb outside
  the sandbox, and follow .cursor/rules/adb-headset.mdc before saying the
  headset is disconnected. If a step needs the wearer, write the exact steps
  for the user and wait. Do not report it as verified.

After each task:
- Update docs/stability-plan.md (mark the task done with the date and
  evidence), docs/architect-handoff.md if a contract changed,
  docs/xr-regression-requirements.md if you fixed a regression, and the
  "Architect handoff state" section of AGENTS.md.
- Report what changed, which checks ran and their results, what still needs
  a headset observation, and any fallback or risk you found but did not fix.
- Do not commit unless the user asks. Never commit .agent-artifacts/.

Stop and ask the user when a task would change accepted behavior, when the
headset shows a new crash signature, or when two documents conflict about
intended behavior.
```

## Status

| ID | Status |
| --- | --- |
| T0.1 | Done 2026-11-27 on `40c5078`. The `gltf_lifecycle` stub `Entity` gained `setEnabled`, and the check now also covers `CurvedMonitorInput.detach()`: it disables and unparents the entity, does not dispose it, keeps the shared material borrowed, and is idempotent. `python3 scripts/verify.py` passed 32 of 32 (Rust 3, Python 2, JVM 27). Only check code changed, so the Android build and headset were not needed. |
| T0.2 | Condition met at `40c5078`: the in-flight work was committed and `git status` was clean when T0.1 started. Recheck before each later task. |
| T1.1 | Code complete 2026-11-27, headset observation pending. `NativeJournal.kt` (platform-free, tag `FloatdeskNative`, 512-line ring) records each native operation before it runs. The magnifier and companion panes, the desktop in `MonitorWarp`, curved input, corner handles, system controls, frozen snapshots, layout axes and grab guides all route through it. `scripts/xr-crash-report.py` writes a bounded report into `.agent-artifacts/crash-reports/` and keeps the newest 10. `jvm-native_journal` is new, and `jvm-monitor_warp` asserts that the curved create and dispose are recorded. JVM 28 of 28 and Android build plus lint pass. On the device, the build launched and journal lines reached logcat with the PID and fields, but the headset was unworn and locked, so no pane or wake sequence was observed. See `docs/stability-findings-2026-11-27.md`. |
| T1.2 step 1 | Code complete 2026-11-27, headset observation pending. `NativeVideoSurface.kt` holds the platform-free `NativeSurfaceLifecycle` and the `NativeVideoPort` interface. Magnifier and companion panes allocate, settle texture initialization, attach the producer and input, present, hide and retire through it, and an out-of-order request is refused and journaled as `op=refused`. `jvm-native_surface_lifecycle` is new. JVM and Android build plus lint pass, and the build launched on the headset without a crash (unworn, so no pane presented). |
| T1.2 steps 2 and 3 | Implemented for the curved path. `MonitorWarp` tracks curved collider attachment and retires it after detaching the producer, before queued geometry unparenting. The desktop now journals the first compositor swap on each active output, tagged with the native canvas generation and projection. This gives the migration a baseline for first presentation on cold start and projection changes. The architect review retains the desktop texture-size-then-producer ordering. The curved desktop canvas now uses the shared lifecycle to track allocation, texture readiness, output binding, collider attachment, presentation and retirement. The Compose-owned flat output keeps its existing path. The wearer confirmed both flat and curved projection switching. On 11 December the lifecycle and monitor-warp JVM checks passed. The headset cold start and same-process doze recovery passed. That run did not reach full sleep. On `0320963`, cold start and doze recovery passed again after sharing native allocation. The wearer confirmed curved-to-flat-to-curved presentation and hand aim. Focus enlargement and the recurring gray wake are recorded in the architect handoff. |
| T1.3 | Partial through `1215bed`/`0953b70`. Desktop cutouts, cursor topology, gaze, companion placement and toolbar fitting read `SubmittedSurfaces`. Layout adjustment and magnifier toolbar targeting now use the same presented pane records, replacing the parallel readiness maps. The Compose runtime owns the registry. Reference-pane input now uses the presented record. Desktop gaze, hover, cursor indicator and foreground clearance read submitted desktop geometry. The desktop cursor topology now reads submitted geometry while keeping the origin-relative map reference. During a brief output handoff it allows the previous host map lease to expire naturally. Composited desktop input now reads the source mapping of the last swap on the active output. The direct-decoder fallback keeps the configured mapping because it has no compositor metadata. The wearer confirmed click targeting. Desktop topology uses the mapping published with the submitted desktop geometry for the exact active output. It retains the previous host lease until a new output has presented. The logical desktop uses a single affine reference and exact pixel adjacency across screens. The wearer confirmed that the physical cursor crosses the desktop and magnifier boundary after publication moved to the registry. They noted a small apparent-position offset, already deferred with the 2D projection work. The wearer confirmed the desktop cursor indicator works. The desktop indicator reads its source mapping from the same submitted desktop record as its geometry. The reference now publishes the spacing mapping of its own last successful swap. Tap to focus and window drag use that reference mapping, including the extended drag mapping across gaps. The wearer confirmed that both work. Reference focus outlines use the same presented mapping to clip and place their rectangles. The wearer confirmed the desktop typing label appeared correctly. Its host-pixel clipping shares the published source bounds and spacing conversion with desktop window toolbars, which the wearer confirmed look correct. The two-hand grab handoff remains open. The T1.3 section lists the known fallback paths and their replacements. Physical-mouse wobble remains unverified. |
| T2.1 | Partial 2026-11-27. Every splice marker in the checks now goes through `marker()` in `checks/production_sources.py`, which fails with the check name, the missing text and the remedy. The shared `kotlin_body()` helper includes whole production files. The submitted desktop geometry record now compiles as a whole source file in the gesture, surface registry and monitor warp checks. Desktop gaze and native pose-delta calculations also compile whole in the gesture check. The focus interaction check compiles the whole toolbar and snap-grid layout module. The gesture check no longer loads the unused toolbar layout. The gesture and resize-beam checks compile the shared grab-guide geometry as a whole file. The gesture check compiles the full mouse gesture controller and pinch policy. The arrangement, diagnostics, focus and magnifier checks compile the shared focus rectangle directly. The wearer confirmed magnifier video and input on `7fd541f` after the resource owner gained direct attachment and retirement checks. Retained aperture geometry is now checked against the real mesh in the focus check. The wearer confirmed the wide-to-tall transition on `6521717` after two Mountlet crashes. Both aborts and an independent desktop setter fault are recorded in the crash inventory. The magnifier transition check compiles the native pane reuse policy directly and tests rendered-to-canvas aperture sizing. The RTP and frozen-frame checks compile whole production files for packet assembly and GLB generation. The monitor lifecycle, submitted surface hit, default desktop layout and palm input epoch checks compile their production code without declaration splices. The display request check compiles the production request and retry policy directly, including preservation of operation IDs and read-only reconciliation. The wearer confirmed Settings → Workspace refresh. The pointer-dispatch check now compiles the production sender and exercises loopback UDP, coalescing, press and release edges, retries and reconnect isolation. Monitor reconciliation now lives beside the default layout policy in `DeskLayout.kt` and runs from that whole production source in the monitor-management check. The workspace model now lives in `WorkspaceModel.kt`. The focus-interaction, monitor-management and workspace regression JVM checks load its complete source. The focus, gesture and workspace regression checks load the shared pose math from `PoseMath.kt` as a whole file. The focus-interaction check loads the complete host workspace metadata model for window ownership, hover and visible-rectangle mapping. The status JSON decoder lives in `WorkspaceInfoJson.kt`. The same check loads `CursorTopology.kt` whole for cursor-map geometry and routing, with JSON serialization in `net/CursorTopologyJson.kt`. Palm actions and default menu layout now compile from the whole `PalmMenuLayout.kt` file in the gesture check. The gesture check also loads the complete custom palm layout model for button movement, labels and hit testing. Compose editing and JSON preferences are separate. The gesture check loads palm contact geometry, pose and hand shape predicates from the whole `PalmContact.kt` file. The gesture check now loads the native hit-position adapter whole and has no declaration slices. The magnifier transition check executes the flat and curved texture-size retry and settle sequence directly. It also executes the pane reuse decision for authored sizes, child apertures and ordinary geometry. Transient capture debounce is covered directly for standalone panes, initial children, and changes in either capture dimension. Spherical aperture eligibility, canvas extent and the first-frame reveal order now run directly in the magnifier check. Rejected presentations skip the mesh defer and reveal, and only a captured region defers the mesh before reveal. The native journal and lifecycle checks compile the original Kotlin files with their imports intact on a plain JVM. Native integration source assertions remain. |
| T2.2 | Started with XR session observation. The lifecycle observer, capability listener and pause-save callback now live in `WorkspaceSession.kt`. Wake readiness, Full Space retries and output recovery now live there too. The runtime supplies the saved origin and root-remount callbacks. Cold start and same-process doze recovery passed after the observer extraction. Full standby on 4 December produced one native missing-renderable abort shortly after activity resume and one wearer-confirmed recovery in the same process and scene generation. See the [full standby wake abort](xr-crash-routes.md#full-standby-wake-abort-4-december-2026). Desktop-versus-pane gaze arbitration is now pure production code with a JVM check. Focus, window-grab and Hand Mouse activation gates now compile and run on the JVM, including support-pane aim and continuing an active mouse gesture. The runtime still owns native input collection and gesture dispatch. Cursor topology publication now lives in `WorkspaceCursorPublication.kt` and retains the existing geometry, gating and host lease behavior. The build passed cold start, and the wearer confirmed the physical cursor transfers both ways at the visible pane edge without jumping. The wearer confirmed the reference focus outlines and desktop typing labels on build `9cbb997`. The toolbar anchor now reads the submitted registry in a separate JVM-tested unit. Shell panel placement keys and magnifier hand target routing now compile as whole units in the focus JVM check. The wearer confirmed that Hand Mouse clicks still land inside the magnified window on build `10fa8ba`. On `cf412e5`, the wearer confirmed window toolbars, dragging and release. Reset support cleared the separate magnifier beam distortion, which remains in the gesture issue notes. On `2624889`, the wearer confirmed gaze still selects the intended window for magnification. Eye resource acquisition, configuration and ray collection now live in `WorkspaceEyeTracking.kt`. The headset log confirms two eye resources after cold start. `WorkspaceToolbarUi.kt` owns the toolbar and snap-grid panel composition and publishes their hit bounds. Window actions are wired from the runtime. On `0a27b8d`, the wearer confirmed toolbar Focus frames the selected window after extracting the focus reply mapping. Background pinch sampling now runs in `WorkspacePinchCapture.kt`. The wearer confirmed desktop Hand Mouse pinch-click on `e97e9a9`. The wearer confirmed hand aim and snapping in the grid on `2af53cd`. Companion placement from submitted parent geometry now compiles as a separate unit in the focus check. The wearer confirmed Mountlet Files presented beside and in front of Mountlet on `bc794ff`. Companion composition now lives in `WorkspaceCompanionPanes.kt`. Reset support now gathers its inputs in `SupportResetInputs.kt`. The wearer confirmed Reset support on `7213cff`, and the journal recorded a reset of both magnifier sizes. |
| T2.3 | Done 2026-11-27, wearer run pending. `scripts/headset-matrix.py` runs device detection following the adb rule, cold start and sleep/wake (through `check-xr-wake.py`). It prompts for ten wearer scenarios, checks the crash buffer after every scenario, calls `xr-crash-report.py` on a new crash, and writes `.agent-artifacts/headset-matrix/matrix-<stamp>.{json,md}`. Smoke-tested against the sleeping headset with `--auto-only --only workspace-close`. |
| T2.4 | Done 2026-11-27. The Rust and Kotlin decoders accept unknown trailing bytes after the fields they validate, and `MonitorStatus` skips unknown extension tags. This also fixed `decode_layout`, which checked for 11 bytes but read 13, so a short entry panicked instead of being rejected. The tests are `compatibility_tests` in `control.rs` and new cases in `jvm-monitor_management`. Default verify passes 34 of 34, Android passes, and integration passes 8 of 8 outside the sandbox. |
| T1.4 | Partial. Curved desktop creation and pane replacements share the transaction scheduler. Curved desktop retirement is queued on the shared scheduler. The wearer reported initial Reset support stability followed by failures after repeated Restore and Reset. The missing Mountlet child was fixed and its two-magnifier presentation confirmed. On 3 December the wearer reported stable support rescaling and Reset support, and confirmed resizing the magnifier with Mountlet Files open works. The exact repetition counts were unreported. The matrix now names the magnifier as the resize target. Separate native crashes in the device buffer have no confirmed wearer action. See the [desktop shape crash follow-up](xr-crash-routes.md#desktop-shape-crash-follow-up-3-december-2026). See the [Restore, Reset and Mountlet follow-up](xr-crash-routes.md#restore-reset-and-mountlet-follow-up-30-november-2026-evening). Fresh journaled aborts recurred with serialized allocations around shell panel, fixed magnifier and reference pane startup. See the [journaled startup abort](xr-crash-routes.md#journaled-startup-abort-after-serialized-allocation-30-november-2026-evening). |

**10 December wearer stress follow-up.** The wearer reported Mountlet and support operations working overall, with no abort reported in that run. A magnifier resize handle stopped responding past a certain point, and one Reset support left a magnifier at the wrong size while showing Mountlet. The handle accepts finite factors above its minimum and `resizedMagnifier` has no explicit maximum enlargement, so the reported ceiling is tracked as a bug. The trace does not show whether tracking stopped or the preview ceased to follow valid factors. PID 22995 retained three Reset support actions at 14:56:00, 14:56:32 and 14:57:13 headset log time, all marked applied. At the first reset, both magnifier slots showing the same capture owner rebuilt, and at the next two resets one slot rebuilt. A canvas allocation size is not the final presented aperture size. The trace cannot identify which reset showed the issue or whether the mismatch was in the authored record, preview transform or presented aperture. Capture: `.agent-artifacts/native-repro/20261210-reset-resize-pid22995.log`. Treat the stress gate as open pending a counted run with correct resets. For the next recurrence, correlate the affected slot’s saved dimensions, resize factor and presented aperture size.

The wearer flagged another occurrence immediately after Reset support at 15:05:23 headset log time. PID 22995 continued running. Two Mountlet magnifiers rebuilt and presented within 2.2 seconds. Startup geometry reported 0.584 × 1.062 and 0.935 × 1.700 for the two slots in scene units. The journal identifies both slots and their canvas transactions. The wearer identified the affected magnifier by its expected move from the left to the bottom right. The reported failure was size. Saved layout history showed one reset record with a tall aspect and the other with a wide aspect, though both displayed the same tall Mountlet capture. Reset computed size from the saved aspect and the renderer then fitted the live aspect to the resulting extent. Reset now uses the submitted aspect for each visible magnifier and retains the saved aspect for hidden magnifiers. The JVM check covers two slots with different saved aspects presenting the same tall capture. Reset now logs the before and after saved size per slot, and corner resize logs the final factor and starting extent. Capture: `.agent-artifacts/native-repro/20261210-reset-recurrence-pid22995.log`. The wearer confirmed Reset support looked correct on the presented-aspect build. Both slots recorded matching sizes before and after the app restarted. The crash occurred in the subsequent saved-layout restore batch. See the [shell material abort](xr-crash-routes.md#saved-layout-restore-and-shell-material-abort-10-december-2026).

| T1.6 | Measurement implemented. The native journal reports live, retired-and-retained, and released video canvas counts after successful app-owned allocations and retirement. Counts are process-wide. A queued desktop retirement stays live until its transaction removes the canvas. The retained total is cumulative and does not measure SceneCore memory or prove that the runtime still references each surface. On 2026-12-01 the measurement build passed cold start and logged five live canvases and zero retirements (PID 9599, flat projection). JVM checks cover retirement and duplicate notification. A host-side capture on 2026-12-01 recorded about one hour of surface churn in PID 14761, ending at 20 live, 283 retired and zero released. Of the retirements, 42 belonged to Mountlet Files. This completes measurement only. The counters measure app retirement events rather than bytes retained by SceneCore. A resource reuse or release policy remains open. Capture: `.agent-artifacts/surface-soak/20261201T125651.log`. |
| T1.5 | Implemented in the origin-relative model, including startup and wake reseating, history and saved layouts, Reset and Align. The wearer confirmed launch/wake repositioning and viewing-distance behavior. See the implementation status above for verification details. |
| T3.x | Not started. T3.1 is partly satisfied (see the architect review). |
