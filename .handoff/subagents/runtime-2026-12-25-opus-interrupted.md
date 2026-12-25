# Handoff: `runtime` refactor area (client root package plus `input`, `tracking`, `workspace`, `settings`, `diagnostics`)

Written 25 December 2026, 01:45, after the session was cut off by a usage limit. The previous session
was a subagent working for the integrator described in `/home/eh930/.cache/fdwork/BRIEF.md`.

This file is the only write into `~/project/apps/floatdesk`. All implementation work lives in the
isolated copy. Do not treat this handoff as a finished report for the brief.

## 0. State of the working copy right now

- Working copy: `/home/eh930/.cache/fdwork/runtime`. Tag `base` = commit `1a8adcd`.
- `git status`:
  - modified: `workspace/LayoutRecordJson.kt`, `workspace/WorkspaceJson.kt`, `workspace/WorkspaceStore.kt`
  - untracked: `workspace/WorkspaceMigration.kt`, `client/android-xr/checks/workspace_store.py`
- Nothing has been committed after `base`.
- `python3 scripts/format-kotlin.py --check` currently exits 0 on the copy, including the new files.
- The new JVM check `workspace_store` has **never passed**. Last run failed at compile time:
  `unresolved reference 'deskLayout'` at two call sites inside `WorkspacePlacement.kt`. The check
  joins production files by name and does not pull in `DeskLayout.kt`. A later `sed` meant to add
  that file used the wrong indent (`    "WorkspaceModel.kt"` vs the file's 8-space indent) and did
  not change `workspace_store.py`.
- The client has **not** been rebuilt since the store edits. `build.sh runtime` was not run after
  the first source write.
- Baseline, taken on the untouched copy before any edit: `fmt.sh runtime` left 0 changes,
  `build.sh runtime` compiled, and all 30 JVM checks passed (`check.sh runtime`).

## 1. Assignment and scope

Refactor one area of Floatdesk so that a person can understand, navigate, change and debug it, with
behavior unchanged apart from confirmed bug fixes. Read `BRIEF.md` in full first; it is binding.

- Area: `client/android-xr/app/src/main/java/dev/floatdesk/client/*.kt` and
  `{input,tracking,workspace,settings,diagnostics}/**`, plus the checks that load those files.
- Named problems from the original prompt:
  - `WorkspaceRuntime.kt` (~2090 lines). `FloatdeskApp` is one composable with one long gesture
    loop. Make the per-frame order visible. Group remembered state into named holders. Turn the
    loop body into named steps in the same order. Keep the hot loop JIT-compilable (small methods)
    with platform maintenance calls outside the loop body. Compose semantics must not change:
    effect keys, composition order, which reads cause recomposition, same-frame writes.
  - `WorkspaceStore.load()`: separate migration of old files from repair of invalid values.
    Document which saved versions each migration serves. Saved keys and defaults stay the same.
  - Mixed responsibilities and long functions: check and split `WorkspacePlacement.kt`,
    `WindowInteraction.kt`, `MonitorManagerPanel.kt`, `DiagnosticsOverlay.kt`, `MouseGestures.kt`.
  - Gesture thresholds in `PinchPolicy`: no change in value or meaning.
  - `store.viewerReference`: do not change it.
  - Bug review: unsaved or derived-pose saves, held input after pause or tracking loss, stale
    lambdas, exceptions that end the loop.

### Owner decisions (turn 2, binding)

1. **Damaged file wipes the workspace: fix.**
   - A bad row or field costs only that row or field.
   - A malformed `layout-history.json` must never affect the workspace.
   - If `workspace.json` cannot be used at all, keep a copy of the original beside it before
     anything can overwrite it, using the archive naming `WorkspaceStore` already uses.
   - Keep all JSON keys and defaults.
   - Test the null row, the wrong `entries` type and an unparsable file, each including the
     following save.
2. **Stale palm-editor capture: fix** so the loop reads the current value. Change `focusReasons`
   only if the code or requirements show editing is meant to block focus taps; otherwise report it.
3. **Exceptions in the gesture loop.**
   - A failed save is logged, does not end the loop, and leaves the previous file intact.
   - A failed pose conversion skips that frame.
   - Always rethrow `CancellationException`.
   - No single catch around the whole loop body.
   - When a frame is skipped, a held button cannot stay pressed.
4. Remove the four redundant session null checks.
5. Keep `viewerReference` as it is and document who reads it.
6. Proposed split points are approved. In `WorkspaceRuntime.kt` keep coroutine boundaries,
   `LaunchedEffect`/`remember` keys, composition order, and order of work inside one tick identical.
7. Other agents are changing `pane`, `toolbar`, `layout`, `palm`, `cursor`, `net`, `media`: keep
   the names and signatures called there. Nobody is on `desktop`, `geometry`, `surface`,
   `manipulation`: stay out apart from minimal edits, and list those.
8. Keep each fix separate from the splits in the report, with a regression test where the JVM can
   run the code.
9. Finish with the report the brief asks for (at most 700 words, the listed sections).

### Working rules that matter most

- Edit only in `/home/eh930/.cache/fdwork/runtime`. Never touch `~/project/apps/floatdesk` except
  for this handoff file, which the owner asked for. Commit freely in the copy, never push, never
  `git stash`. Leave no stray files.
- Run every command with `required_permissions: ["all"]`.
- Tools: `~/.cache/fdwork/build.sh runtime`, `~/.cache/fdwork/check.sh runtime [names]`,
  `~/.cache/fdwork/fmt.sh runtime`, `python3 scripts/check-native-wiring.py`.
- Never use adb, never stop processes by name, never run the integration group, never start the
  host against the real display, never create or remove displays.
- Do not edit `docs/`, `AGENTS.md` or `README.md`; report what they should say.
- JVM checks join whole production files into one package-less Kotlin file and drop Android and
  app imports (`checks/kotlin_harness.py`). Top-level names must not collide. Pure logic must not
  mention Android types without substitutes. Every new file must be added to the `production(...)`
  list of each check that needs it. `scripts/verify.py` auto-discovers `checks/*.py` except
  `kotlin_harness.py` and `video_compositor_device.py`.
- Comments describe the code as it is; no history words, no task numbers. ktfmt, explicit imports,
  no wildcards, `internal`/`private` by default.
- Do not change gesture thresholds, native call order, frame/coroutine boundaries, thread/lock
  order, journal lines, log text that `scripts/` parses, wire format, or saved JSON keys/defaults.
- Java smoke tests keep these names, package and Java-visible signatures: `DiagnosticsCanvas.INSTANCE.draw/drawSurface`,
  `DiagnosticsGeometryKt.hudSurfaceLayout`, `HudGlyphTexture`, `workspace.Pose`,
  `workspace.WorkspaceStore`. The smoke test also calls `store.setViewerReference(...)`, which is
  the Kotlin property setter for `viewerReference`.
- `scripts/check-native-wiring.py` reads `tracking/HandJointSnapshot.kt` and
  `pane/WindowMagnifierPanel.kt` by path.
- `floatdesk-live.service` runs from the live checkout. Do not replace that binary.

## 2. Files investigated

All of these were read at least once. Line numbers for files that have not been edited are from
`base`. Line numbers for the three modified store files and the two new files are the current
working-tree numbers.

### Root package (untouched)

- `WorkspaceRuntime.kt` (2089). `FloatdeskApp` starts at line 148. Gesture loop
  `LaunchedEffect(session)` is lines 825–1711. `palmEditing` is `val palmEditing = palmEdit != null`
  at line 621. The loop captures it as a `final boolean` (verified with `javap` on the compiled
  class before any edit). Loop uses: `updateVisibility` ~1175, `updateGaze` ~1248,
  `WorkspaceInputGate` ~1505. Composition uses at ~625 and ~1799 are current because they recompose.
- `MainActivity.kt`: creates `WorkspaceStore(File(filesDir, "workspace.json"))`.
- `WorkspaceSession.kt`, `InteractiveState.kt`, `WakeTrace.kt`.

### Workspace (partially edited)

- `WorkspaceStore.kt` (now 317; was 267). Load, history, slots, save, archive, write.
- `WorkspaceJson.kt` (now 298; was 309). Encode/decode of `workspace.json`.
- `LayoutRecordJson.kt` (now 103; was 65). Strict decode plus new lenient recover.
- `WorkspaceMigration.kt` (new, 89). Named load steps.
- `WorkspaceModel.kt`, `DeskLayout.kt`, `LayoutRecords.kt`, `LayoutSnapshot.kt`,
  `WorkspaceEdits.kt`, `WorkspacePlacement.kt` (628, still over the 600-line aim).

### Input, tracking, settings, diagnostics (untouched)

- `input/`: `WindowInteraction.kt` (549), `MouseGestures.kt` (365; `update` starts at 95,
  `PinchFrameBuffer` at 307), `WorkspaceGestureDispatch.kt` (284), `WorkspaceInputGate.kt` (48),
  plus `PinchPolicy.kt`, `PointerControl.kt`, `GazeStabilizer.kt`, `HandMouseAim.kt`,
  `MouseDragBeam.kt`, `PanelGazeInput.kt`, `FocusInteraction.kt`, `WorkspaceAimRays.kt`,
  `WorkspacePointerRouting.kt`, `WorkspacePinchCapture.kt`.
- `tracking/`: `WorkspaceTrackingPlacement.kt` writes `store.viewerReference` and
  `store.viewerUnitsPerMeter` every reliable frame. Also `HandJointSnapshot.kt`, `HandPoses.kt`,
  `HandTrackingQuality.kt`, `TrackingGuard.kt`, `WorkspaceEyeTracking.kt`,
  `WorkspaceHandTracking.kt`, `WorkspaceHeadTracking.kt`, `EyeTrackingLifecycle.kt`.
- `settings/`: `MonitorManagerPanel.kt` (466), `ScreenArrangementEditor.kt` (260, wildcard
  imports), `WorkspaceSettingsPanel.kt` (wildcard imports), `ScreenArrangement.kt`,
  `ViewStatusPanel.kt`.
- `diagnostics/`: `DiagnosticsOverlay.kt` (390; unused `androidx.xr.runtime.math.Pose` was noted
  in the first review), `DiagnosticsGeometry.kt`.

### Checks that load area files

| Files | Checks |
|---|---|
| `MouseGestures.kt` | focus_interaction, gestures, hand_quality, mouse_gestures |
| `WindowInteraction.kt` | focus_interaction |
| `WorkspacePlacement.kt` | focus_interaction, workspace_regressions |
| `WorkspaceModel.kt`, `DeskLayout.kt` | focus_interaction, monitor_management, workspace_regressions |
| `TrackingGuard.kt` | dynamic_projection, gestures, workspace_regressions |
| `WorkspaceTrackingPlacement.kt`, `WorkspaceEdits.kt` | workspace_regressions, which stubs `WorkspaceStore` (`viewerReference`, `viewerUnitsPerMeter`, `save`, `recordLayout`, `hasLayoutHistory`) and `Log` with only `i`/`w` |
| `PointerControl.kt` | diagnostics_geometry, focus_interaction, gestures, hand_quality, mouse_gestures, resize_beam |
| `GazeStabilizer.kt` | diagnostics_geometry, focus_interaction, mouse_gestures |
| `DiagnosticsGeometry.kt` | diagnostics_geometry |
| `PanelGazeInput.kt`, `EyeTrackingLifecycle.kt` | panel_input |
| `ScreenArrangement.kt` | screen_arrangement |
| `HandTrackingQuality.kt` | hand_quality |
| `HandJointSnapshot.kt` | hand_snapshot |
| new `WorkspaceStore.kt` and friends | only the new `workspace_store.py` so far |

`workspace_regressions.py` does **not** load `WorkspaceStore.kt`. Its `Log` stub has
`w(tag, message)` with two arguments. If a later split causes that check to load the real store,
the stub must gain the three-argument `w` and the store files must be added.

## 3. Architectural findings

### Workspace files

Three files sit beside each other: `workspace.json`, `layout-history.json`, `saved-layouts.json`.
`write()` uses a temp file plus atomic move, so a failed write leaves the previous file. Original
archive naming in `readLayoutFile`: `$stem.v1.json`, then `$stem.v1.1.json`, and so on, by
`Files.move`.

`load()` originally wrapped everything in `runCatching{}.getOrElse{WorkspaceFile()}`. That is why
one bad row or a bad history file returned defaults, and why the next save overwrote the real file.

Migrations inside original `load()`:

- `schema_version` < 2, or any of `layout_origin`, `viewer_reference`, `viewer_units_per_meter`,
  `anchor_uuid`, `support_basis`, `cursor_map_reference`: convert through `inOriginFrame`.
- Missing or bad `layout_records`: fall back to `toLayoutRecords()`.
- A saved view center other than .5: restore the authored desktop from current history.
- A "reset desktop size" history entry equal to the current layout: recover sizes from the
  previous entry and record `"repair desktop size reset"`.
- Then rewrite the file, copying current keys into the original JSON so unknown keys survive, and
  removing the legacy keys.

Migrations inside `decodeWorkspace`:

- `support_basis` → `layoutOrigin`
- `magnify_window` → default for `gaze_to_focus`
- `mouse_gestures` + `interaction_mode` → `hand_mouse`
- no `farthest_distance_m` with non-empty layouts → `legacyDistances`, 1.5 m

`decodeLayoutRecords` is strict and is shared with snapshots. Snapshot decoding must stay strict.
`window_grab_mode` and `focus_mode` are written and never read; keep the keys.

Android `JSONObject.optDouble` can yield NaN. `JSONObject.put` of a non-finite double throws.
`JSONObject.toString()` returns null on a non-finite value; `toString(2)` throws.

### Gesture loop tick order (must stay identical)

1. `delay(50 or 10)`, tick++, eye permission, `eyeTracking.update`
2. not-resumed branch: release everything, delay 100, continue
3. reacquire after wake
4. followGeneration check
5. acquire hands (tick%50==1), `retryMissing` (tick%25==1)
6. head pose and view angles
7. root null → clear and continue (lines 964–968). Does **not** release a held mouse button.
8. coordinates `runCatching` → continue (972–978). Does **not** release.
9. invalid units → continue (980). Does **not** release.
10. `trackingPlacement.update`
11. eye rays, HUD reading. `eyeTracking.rays` is an unguarded `deskPose` path.
12. desktop guide range, `detailDebug`
13. grips HEAD/VIEW_DIRECTION/VIEWER, `magnifierViewer`. Viewer midpoint `deskPose` at ~1100 is unguarded.
14. `sampledHands.set`, `handFrames.sample` (unguarded conversion)
15. notes (tick%100)
16. fist state
17. `palmInteraction.updateVisibility`, eye permission request
18. `originInteraction.update` (outside any catch)
19. `advanceDesktopGrabs`, hoverHands, `acquireDesktopGrab`
20. `palmInteraction.updateGaze`
21. `workspaceGazeFrame`, `pointerControl.choose`, dimPointer
22. `resolveWorkspaceMouseAim`
23. typing poll and lock
24. `toolbarUi.updatePresence`, `windowSelection.update`
25. focus contacts and hover
26. `toolbarUi.updateHover`
27. `WorkspaceInputGate`, `gestureDispatch.dispatch`
28. previews, `referenceInk`, desktop overlay
29. guide renderer and draw closure (already in `runCatching`)
30. follow lock

Pause branch (871–931) does try to release: it calls `mouseGestures.update(..., false, true, ...)`
and then `release.target?.hostPoint(...)`. If `hostPoint` is null, no release is sent.
`WorkspaceGestureDispatch` lines 249–256 send a move only when `target != null && hostPoint != null`,
so a drag-release edge with a null host point also sends nothing. Host `X11Mouse.expire` releases a
held left button after 300 ms without input; that is a host fallback, not a client guarantee.

Loop `invokeSuspend` was 11,056 bytes of JVM bytecode; `FloatdeskApp` was 18,619. ART huge-method
threshold is about 10,000 code units. Named tick steps must stay small enough to JIT.

### Palm editing and focus

`WorkspacePalmInteraction.updateVisibility` (lines 43–102): when the palm is missing,
`if (!editing) panel = null`. While editing, the panel stays. Poke is skipped while editing.

`WorkspaceInputGate.hardBlock` includes `editingPalm`. `focusReasons` checks `palmPanel` but not
`editingPalm`, `thermalPaused` or `layoutMode`. Once the loop reads the current `palmEdit != null`,
`updateVisibility` keeps `panel` open during editing, so `palmPanel` is true and `focusReasons`
already blocks focus taps. That is why the previous session concluded `focusReasons` probably
needs no change.

The requirement at `docs/xr-regression-requirements.md` line 26 reads: "Editing holds the panel
open, gates normal actions … A missing palm, transient hand tracking, or renderer remount must
preserve the edit session and draft." The owner's quoted sentence "Edit holds the menu open and
blocks its normal actions" was not found verbatim.

Remaining gap, report only unless the next session decides otherwise: the pause branch
(`WorkspaceRuntime.kt` line 903) and the root-null branch (line 965) set `panel = null` during an
edit. Focus is then not blocked until the palm is seen again. That also conflicts with "preserve
the edit session".

`palmAction` at line 625 already reads the composition-time `palmEditing`, so menu actions are
gated. The bug is only the captured loop value.

### `viewerReference`

Written every reliable frame in `WorkspaceTrackingPlacement`. Not persisted. Readers, all still
valid after the store rewrite:

- `resetDesk` in `WorkspaceRuntime.kt` (~422): fallback after `magnifierViewer`
- focus-reply effect (~475): preferred over `displayHead`
- `monitorPlaced` in `WorkspaceEdits.kt` (lines 15–16): with `viewerUnitsPerMeter`, for depth of
  non-free placements outside layout mode

The new KDoc on `WorkspaceStore.viewerReference` documents those three readers. Do not persist it.
`VideoCompositorSmoke.java` still asserts that saved JSON has no `viewer_reference`.

### Redundant session checks

All four sit inside `if (session != null && pixelDensity != null)` at line 1760:

- 1882 `session != null &&` before `WorkspaceFixedMagnifiers`
- 1940 `session != null &&` before `WorkspaceShellPanels`
- 1981 `if (session != null && magnifierRoot != null && ...)`
- 2007 `session != null &&` before `WorkspaceCompanionPanes`

Smart-cast of `session` inside that block makes them redundant. Removing them must not change
composition order.

### Approved split points (not started)

- `WindowInteraction.kt`: snapping geometry (`constrainWindowMove`, `snapWindowMove`,
  `windowWorkArea`, `snapWindowDrop`, `windowGridCell`), grab controller (`WindowGrabController`),
  drag ray (`WindowDragRay`).
- `MonitorManagerPanel.kt`: one composable per settings page (composables at 37, 280, 309, 353, 413).
- `DiagnosticsOverlay.kt`: `DiagnosticsPanel` apart from `HudGlyphTexture` and `DiagnosticsCanvas`.
  Keep the Java-visible names.
- `MouseGestures.kt`: break up the ~200-line `update`; move `PinchFrameBuffer` to its own file.
  Do not change `PinchPolicy` values.
- `WorkspacePlacement.kt`: `ViewLayers` depth policy (lines 11–107), origin transforms
  (`originTransform`, `moveLayoutOrigin`, `workspaceSeat`, `seatOrigin`, `recoverOrigin`, rebase),
  desktop framing/reset/focus (`resetDesktopAroundSeat`, `restoreDesktopFraming`,
  `resetDesktopForViewer`, `restoreDefaultDesktopSize`, `fitDesktopInView`, `focusDesktopRegion`,
  `fixedDesktopDepth`).
- `WorkspaceStore.load()`: named migration and repair steps. **This split is partly done** via
  `WorkspaceMigration.kt`.
- `WorkspaceRuntime.kt`: state holders, palm actions, tick steps, pane composition.

## 4. Bugs, regressions, and inconsistencies

### Confirmed before any edit (verified)

1. **Data loss.** A null monitor row, or `"entries":{}` in history, made `load()` return default
   settings. In the null-row case the next save overwrote the real file. An unparsable history
   file was already handled by the old `readLayoutFile`. An unparsable `workspace.json` was not
   run separately in the first reproduction, but `load()` returned defaults for it with no archive.
   Reproduced against production store code with a scratch `org.json` built from
   `~/Android/Sdk/sources/android-37.0/org/json/*.java`. That scratch directory was deleted.

2. **Stale `palmEditing`.** The gesture loop captured the composition-time boolean. After the
   wearer opened the palm editor, the loop still saw false. Verified with `javap` on
   `WorkspaceRuntimeKt$FloatdeskApp$22$1`.

3. **Unguarded exceptions.** `store.save` / `recordLayout` and the other writes can throw from I/O,
   or `JSONException` on non-finite values. Unguarded `deskPose` calls: `eyeTracking.rays`,
   `handFrames.sample`, the viewer midpoint, `wristInDesk`. The pause branch's `guideRenderer`
   calls and `originInteraction.update` are also outside any catch. An exception ends the
   `LaunchedEffect(session)` loop.

### Suspected, not to be fixed unless confirmed (report with file and line)

- `DeskLayout.reconcileMonitors` places new screens at tracking-space `(x, 0, -1.2)` rather than
  relative to the origin frame. `workspace/DeskLayout.kt` lines 54–56.
- A pause during a layout gesture sets `manipulating=false` without `recordPlacement`
  (`WorkspaceRuntime.kt` line 879), so it gets no history entry.
- An exception in the `captureWorkspacePinches` child coroutine (`WorkspaceRuntime.kt` line 831)
  would cancel the gesture loop.
- Pause and root-null clear `palmInteraction.panel` during an edit (lines 903 and 965).
- `focusReasons` omits `thermalPaused`, `layoutMode` and `editingPalm`. After the stale-capture
  fix, editing is covered through `palmPanel` while the panel stays open. Thermal pause and layout
  mode still do not appear in the reason string; `hardBlock` already blocks gestures.

### Ruled out in the first review

- Pane callbacks use `rememberUpdatedState`, and pane disposal calls `onMoving(false)`.
- Missing saves when Follow ends are harmless: Follow moves only the origin, and the file is
  stored in the origin frame.
- No gravity use in the area packages. The `(0,1,0)` in `DiagnosticsGeometry` is head-local.

### Possible regressions introduced by the unfinished store rewrite (hypotheses, not verified)

These must be checked before the store work is treated as done. The check never ran, and the
client was not rebuilt.

1. **History archive method changed.** Original `readLayoutFile` used `Files.move`, so an old or
   unreadable history/slot file disappeared from its original name immediately. The new code
   leaves the file in place and copies it on the first write (`archiveBeforeWrite` + `Files.copy`).
   The owner asked for a copy of an unusable `workspace.json`. Applying the same copy-on-write
   path to history and slots is a behavior change from the old move. The new check expects
   `layout-history.v1.json` to appear after a later `recordLayout`, which matches copy-on-write,
   not the old immediate move.

2. **Schema-2 file with missing `layout_records`.** Original `load()` derived records from the
   decoded workspace, whose `layoutOrigin` is usually null, so `toLayoutRecords()` used the first
   screen pose as origin. Then it forced `layoutOrigin = Pose()` and applied those records. The
   new `readSavedWorkspace` derives missing records from `inOrigin`, whose origin is already
   `Pose()`. That may be more consistent, or it may move screens. Intact files with records are
   unaffected. The new check's `no-records` case only asserts `sameAs(intact, ...)`.

3. **`attempt` swallows every `Exception`.** That includes programming errors, not only I/O and
   JSON failures. `CancellationException` is an `Exception` in Kotlin; store methods are not
   suspend functions, so this is probably harmless, but the gesture-loop rule to rethrow
   cancellation still applies to the loop itself.

4. **`recordLayout` now saves even when history write fails** (`changed` fallback is `true`).
   That matches the comment "A failed history write must not cost the workspace itself" and the
   new check. Original `recordLayout` wrote history first, then the workspace; a history throw
   skipped the workspace write and escaped to the caller.

5. **`hasPlacementChange` now returns `false` on failure.** Original threw. Callers that skip a
   history record when this is false would skip after a store error. Search callers before
   accepting this fallback.

6. **`layoutPreviews` and `hasLayoutHistory` are not wrapped in `attempt`.** After `readHistory`,
   `entries` is always an array, so `hasLayoutHistory` should be safe. `layoutPreviews` still
   reads `savedLayouts` without a catch.

7. **`readHistory` default index.** When `index` is missing it uses `entries.length() - 1`.
   Original lazy history used `optInt("index", -1)` at load and `getInt("index")` later. A
   history file with entries and no index may now select the last entry instead of none.

8. **`WorkspaceStore` now imports `android.util.Log`.** The JVM check substitutes
   `internal object Log`. `workspace_regressions` does not load the store today. If it starts
   loading it, its two-argument `Log.w` stub will not match `Log.w(tag, message, error)`.

9. **`finiteFloat` treats JSON `null` as the default.** Original `optDouble(name, default)` did
   the same for missing values, but `optDouble("curvature", 0.0)` on a present non-numeric string
   could still yield NaN. The new path is the intended repair. Confirm defaults are unchanged for
   a normal file: the smoke test and the round-trip case in the new check cover that only after
   they run.

10. **Null monitor rows are dropped.** A layout that was `[screenA, null, screenB]` becomes
    `[screenA, screenB]`. That matches "a bad row costs only that row". A layout that was
    `[null]` becomes empty. Original `load()` returned a default workspace for that case.

## 5. Proposed solutions and rationale

These were the intended designs. Only the store/decoder part has been written, and it is unverified.

### Store and decoder (started)

- Decode per row and per field. Drop a null or non-object monitor row. Replace a non-finite
  number with the field default so a later save cannot throw.
- Keep `decodeLayoutRecords` strict for snapshots. Add `recoverLayoutRecords` for `load()`: each
  object without a usable record takes the record derived from that object's own saved pose.
- Validate history on read. Drop entries that are not objects with a `layout` object. If
  `entries` has the wrong type, or the file is unparsable or not schema 2, start empty and archive
  before the first history write. History failure must not throw into `load()`.
- If `workspace.json` cannot be parsed or `restore` throws, return defaults and archive the
  original on the first write, using `workspace.v1.json`, `workspace.v1.1.json`, …
- Catch and log write/encode failures inside `WorkspaceStore`, so every caller is covered,
  including the gesture loop. Keep the atomic temp-file write so the previous file survives.
- Move migration/repair out of `load()` into named functions, and document schema 1 vs schema 2.

### Palm editing (not started)

Read `palmEdit != null` inside the loop, or `rememberUpdatedState`, so the loop sees the current
value. Do not change `focusReasons` unless a later reading of the requirements shows editing must
block focus even when the panel is closed. After the capture fix, editing keeps the panel open,
and `palmPanel` already blocks focus.

### Gesture-loop exceptions (not started)

- Failed save: already intended to be handled inside the store. Confirm every `store.save` /
  `recordLayout` call in the loop is covered, including `WorkspaceTrackingPlacement`.
- Failed pose conversion: catch around each `deskPose` / coordinate conversion, skip that frame,
  rethrow `CancellationException`.
- No catch around the whole loop body.
- One shared "release held input" path for pause and for every skipped-frame path (root null,
  coordinates, invalid units, failed conversion). Send the button release even when the current
  target has no host point, for example by using the last sent point.

### Runtime split (not started)

Keep `LaunchedEffect(session)` as the loop boundary. Extract tick steps as small functions called
in the same order. Keep platform maintenance (`Hand.left/right`, `guideRenderer`, permission
checks) outside the hottest inner methods where the current code already does, and do not move
work across a `delay` or a `continue`. Group remembered state by concern without changing
`remember` keys or composition order.

## 6. Changes already implemented

All of this is uncommitted in `/home/eh930/.cache/fdwork/runtime`. None of it has been compiled
or run.

### `workspace/WorkspaceJson.kt`

- `decodeWorkspace` skips a layout row that is not a JSON object (`optJSONObject`) instead of
  calling `getJSONObject`, which threw on null.
- Monitor, panel, encoder, sharpening, screen spacing and view-center numbers go through
  `finiteFloat`, which returns the previous default when the value is missing or not finite.
- `floatArray` resets a position or rotation to the identity default when any component is not
  finite, so a later save cannot write NaN.

### `workspace/LayoutRecordJson.kt`

- `decodeLayoutRecords` stays strict. Snapshot loading still uses it.
- New `recoverLayoutRecords(json, fromPoses)` keeps every usable record and fills the rest from
  `fromPoses(seat)`.

### `workspace/WorkspaceMigration.kt` (new)

- `LegacyPlacementKeys`, `SavedWorkspace`, `readSavedWorkspace`, `hasSavedFocus`,
  `withDesktopSizesFrom`.
- Documents schema 1 (tracking-space poses plus origin/viewer keys) and schema 2 (origin frame
  plus `layout_records`).
- Intact records still win. Damaged records are recovered per object.

### `workspace/WorkspaceStore.kt`

- File header and KDoc, including `viewerReference` readers.
- `load()` catches a failed read, logs, marks the file for archive, and returns defaults.
- `restore()` applies history repairs, then rewrites an outdated or repaired file. The rewrite
  still copies current keys into the original JSON and removes `LegacyPlacementKeys`. When
  nothing moved, it writes back the exact loaded records to avoid rounding.
- History is normalized on read. Wrong-type or unreadable history/slot files are marked for
  archive. Original unreadable files are copied, not moved, on the first write.
- `save`, `recordLayout`, `saveLayoutSlot`, `restoreLayoutSlot`, `hasPlacementChange` and
  `stepLayout` catch, log, and return a fallback. `recordLayout` still saves the workspace if
  the history append fails.
- `write()` serializes first, archives a marked file by copy, then does the temp-file atomic
  replace.
- Log line `layout action=$reason step=...` is unchanged. Search `scripts/` again before
  changing any log text.

### `checks/workspace_store.py` (new, never passed)

Intended to cover:

- round trip of an intact file
- trailing null row, including the following save
- a replaced null row that drops only that screen
- bad numbers, including the following save
- several damaged-record cases
- missing `layout_records`
- wrong `entries` type, unparsable history, and a history row that is not an object
- unparsable `workspace.json` and a non-object root, including archive naming when
  `workspace.v1.json` already exists, and the following save
- failed save from NaN and from a directory sitting on `workspace.json.tmp`
- history write failure that still saves the workspace
- schema 1 migration
- saved focus crop restored from history
- "reset desktop size" repair

The check uses an `org.json` substitute in `extra_sources`, because there is no portable
`org.json` jar and the first session's SDK compile was a scratch experiment, not a repo check.

## 7. Partially implemented or unverified changes

- The store rewrite is written and formatted, not compiled, not run, not committed.
- `workspace_store.py` is missing `DeskLayout.kt` in its `production(...)` list. That is the
  immediate compile failure. `WorkspacePlacement.kt` calls `deskLayout`.
- The check's `org.json` substitute is untested. Known gaps versus Android, if the next run
  fails for harness reasons rather than product reasons:
  - `JSONObject.put(String, Collection)` / `Map` overloads used by production code may be missing.
    Production calls `JSONArray(preview.toList())` and `JSONArray(it.position.toList())`.
  - `JSONArray` constructor from `Collection` exists. `JSONObject` constructor from a map does not.
  - `keys()` returns `Iterator<String>`. Production uses `for (name in layoutsJson.keys())` and
    `for (key in current.keys())`. Confirm that compiles.
  - Parser does not accept `NaN` / `Infinity` literals. The bad-number case writes the string
    `"NaN"`, which `optDouble` then coerces.
  - `toString(indent)` ignores indent. Production `write()` calls `json.toString(2)`.
- `DeskLayout.kt` must also be added if any other new check loads `WorkspacePlacement.kt`.
- No palm-editing fix, no loop exception handling, no skipped-frame release, no removal of the
  four session checks, no runtime/input/settings/diagnostics splits, no file headers across the
  rest of the area, no wildcard-import cleanup.

## 8. Tests performed and their results

| When | Command | Result |
|---|---|---|
| Before any edit | `fmt.sh runtime` | no changes |
| Before any edit | `build.sh runtime` | compiled |
| Before any edit | `check.sh runtime` | 30/30 passed |
| First review, scratch only | production store + SDK `org.json` | null row and `"entries":{}` returned defaults; next save overwrote the file |
| First review | `javap` on the compiled loop class | `palmEditing` captured as `final boolean` |
| After store write | `fmt.sh runtime` (during the first check attempt) | format check now exits 0 |
| After store write | `check.sh runtime workspace_store` | FAIL, `deskLayout` unresolved |
| After a failed sed | `check.sh runtime workspace_store` | same FAIL; `DeskLayout.kt` still missing from the check |
| After store write | `build.sh runtime` | not run |
| After store write | other JVM checks | not run |
| After store write | `scripts/check-native-wiring.py` | not run |

The last `runtime-checks/all.txt` is from the failed `workspace_store` run, not from the baseline.

## 9. Outstanding investigations and implementation tasks

1. Finish and verify the store fix. Add `DeskLayout.kt` to `workspace_store.py`. Make the
   `org.json` substitute compile. Run the check. Rebuild the client. Run every existing check
   that could see the decoder change (`workspace_regressions`, `focus_interaction`,
   `monitor_management` at least). Read the store diff against the hypotheses in section 4.
2. Fix the stale palm-editor capture in `WorkspaceRuntime.kt`. Add a JVM test only if the loop
   body can be extracted without Android types; otherwise say the headset still needs to confirm
   it. Do not change `focusReasons` unless the requirements require it. Report the pause/root-null
   `panel = null` gap.
3. Guard gesture-loop pose conversions and store writes. Rethrow `CancellationException`. Release
   a held button on every skipped frame, including when `hostPoint` is null.
4. Remove the four redundant `session != null` checks at lines 1882, 1940, 1981 and 2007.
5. Split the approved files. After each move, add the new file name to every check that loaded
   the old file. Keep names and signatures called from `pane`, `toolbar`, `layout`, `palm`,
   `cursor`, `net`, `media`.
6. Across the area: file headers, KDoc, named constants, explicit imports, dead-code removal
   proved by a whole-copy search. Wildcard imports remain in `ScreenArrangementEditor.kt`,
   `WorkspaceSettingsPanel.kt` and `MonitorManagerPanel.kt`.
7. `python3 scripts/verify.py` is not required by the brief's finish list, but
   `scripts/check-native-wiring.py` was in the original plan. Run `fmt.sh`, `build.sh`, and all
   related checks. Read the full diff once.
8. Write the brief's 700-word report. Keep each bug fix separate from the splits.

## 10. Approaches attempted and abandoned

- **Stopping when `BRIEF.md` was missing.** Correct. The owner confirmed that.
- **Compiling Android's `org.json` from the SDK for a one-off reproduction.** Worked for the
  first review. Abandoned as a repo check because the SDK path is not portable. The replacement
  is the substitute in `workspace_store.py`, which has not yet compiled a passing run.
- **Downloading the Maven `org.json` jar.** Blocked in the first session.
- **Changing `focusReasons` for palm editing.** Not done. After the capture fix, editing keeps
  the panel open and `palmPanel` already blocks focus. The remaining hole is the pause/root-null
  clear, which is a different bug.
- **One catch around the whole loop.** Forbidden by the owner.
- **Moving unreadable history files immediately, as the old code did.** The new store copies on
  write instead. That matches the owner's archive request for `workspace.json`. Whether history
  should still move immediately is unresolved; see hypothesis 1.
- **Adding `DeskLayout.kt` to the check with `sed`.** The pattern used 4-space indent; the file
  uses 8. The edit did not apply.

## 11. Exact interruption point

The previous session had just written the store/decoder changes and `workspace_store.py`, run
`fmt.sh runtime`, and run `check.sh runtime workspace_store`. The check failed because
`WorkspacePlacement.kt` calls `deskLayout` and the check did not include `DeskLayout.kt`. A
follow-up `sed` failed to add that file. The session then started another `check.sh runtime
workspace_store`, which failed the same way. The next intended step was to add `DeskLayout.kt`
to the check's `production(...)` list and rerun. That edit was not made. No further source edits
happened after that failed rerun.

## 12. Prioritized remaining actions

1. Add `"DeskLayout.kt"` to `client/android-xr/checks/workspace_store.py` `production(...)`.
   Place it with the other workspace files, after `"WorkspaceModel.kt"`.
2. Run `~/.cache/fdwork/check.sh runtime workspace_store`. Fix compile errors in the
   `org.json` substitute or in the new store code. Then fix any assertion failure. Do not weaken
   the check.
3. Run `~/.cache/fdwork/build.sh runtime` and the existing checks that load workspace placement
   or model files. Confirm a normal save/load still matches the smoke-test expectations: no
   `viewer_reference`, `viewer_units_per_meter` or `layout_origin` on disk; preferences survive.
4. Review the store diff against section 4 hypotheses, especially history copy-versus-move,
   missing-record origin, `hasPlacementChange` fallback, and history default index. Fix only
   confirmed mistakes.
5. Commit the store fix separately from later splits, if committing.
6. Fix the palm-editor capture in the gesture loop. Leave `focusReasons` unchanged unless the
   requirements clearly say editing must block focus with the panel closed. Report the
   pause/root-null panel clear.
7. Make store writes non-throwing for loop callers if any path still throws. Catch failed pose
   conversions per call, skip the frame, rethrow cancellation, and release a held button on every
   skip path, including pause when `hostPoint` is null.
8. Remove the four redundant session null checks.
9. Document `viewerReference` if the store KDoc is later moved; keep the field itself unchanged.
10. Split `WorkspaceRuntime.kt`, `WorkspacePlacement.kt`, `WindowInteraction.kt`,
    `MonitorManagerPanel.kt`, `DiagnosticsOverlay.kt` and `MouseGestures.kt` at the approved
    points. Update every check `production(...)` list. Keep tick order, effect keys and
    composition order identical.
11. Finish headers, KDoc, explicit imports, dead-code search, format, build, all checks,
    `check-native-wiring.py`, and a full diff read.
12. Write the brief's final report, at most 700 words, with fixes listed separately from splits.

## 13. Docs corrections to report, not to edit

- `docs/stability-plan.md` line 130 says the head pose is saved by `WorkspaceStore.save`. It is
  not. `viewerReference` is session-only.
- `AGENTS.md` and the handoff refer to `workspace/Workspace.kt` (now `WorkspaceStore.kt` /
  `WorkspaceJson.kt`), say the runtime is 999 lines (it is 2089), and use older file paths.
- After the store work lands, docs that describe `load()` as all-or-nothing should say that a
  bad row or field is dropped, history damage does not reset the workspace, and an unreadable
  `workspace.json` is archived before the next save.

## 14. Area file inventory at interruption

Root: `InteractiveState.kt`, `MainActivity.kt`, `WakeTrace.kt`, `WorkspaceRuntime.kt` (2089),
`WorkspaceSession.kt`.

`input/`: `FocusInteraction.kt`, `GazeStabilizer.kt`, `HandMouseAim.kt`, `MouseDragBeam.kt`,
`MouseGestures.kt` (365), `PanelGazeInput.kt`, `PinchPolicy.kt`, `PointerControl.kt`,
`WindowInteraction.kt` (549), `WorkspaceAimRays.kt`, `WorkspaceGestureDispatch.kt`,
`WorkspaceInputGate.kt`, `WorkspacePinchCapture.kt`, `WorkspacePointerRouting.kt`.

`tracking/`: `EyeTrackingLifecycle.kt`, `HandJointSnapshot.kt`, `HandPoses.kt`,
`HandTrackingQuality.kt`, `TrackingGuard.kt`, `WorkspaceEyeTracking.kt`,
`WorkspaceHandTracking.kt`, `WorkspaceHeadTracking.kt`, `WorkspaceTrackingPlacement.kt`.

`workspace/`: `DeskLayout.kt`, `LayoutRecordJson.kt` (edited), `LayoutRecords.kt`,
`LayoutSnapshot.kt`, `WorkspaceEdits.kt`, `WorkspaceJson.kt` (edited), `WorkspaceMigration.kt`
(new), `WorkspaceModel.kt`, `WorkspacePlacement.kt` (628), `WorkspaceStore.kt` (edited).

`settings/`: `MonitorManagerPanel.kt` (466), `ScreenArrangement.kt`,
`ScreenArrangementEditor.kt`, `ViewStatusPanel.kt`, `WorkspaceSettingsPanel.kt`.

`diagnostics/`: `DiagnosticsGeometry.kt`, `DiagnosticsOverlay.kt` (390).
