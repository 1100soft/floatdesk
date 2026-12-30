# Desktop-area handoff (interrupted Opus session)

Date of this note: 25 December 2026.
Working copy: `/home/eh930/.cache/fdwork/desktop` (throwaway git repo, HEAD `1a8adcd` tagged conceptually as `base`).
Live tree `~/project/apps/floatdesk` was not edited. This file is the only write into that tree.

**The working copy is currently uncompilable.** Two geometry files were rewritten in place and the declarations that used to live in `MonitorMesh.kt` were deleted without being moved into new files. Restore or finish that split before any other work. Details are in "Changes already implemented" and "Exact interruption point".

---

## 1. Original assignment and scope

The parent agent launched six area agents. This one owned the Android client's `desktop`, `geometry`, `surface` and `manipulation` packages:

```
client/android-xr/app/src/main/java/dev/floatdesk/client/{desktop,geometry,surface,manipulation}/**
```

Related JVM checks: `monitor_warp`, `dynamic_projection`, `native_surface_lifecycle`, `native_journal`, `frozen_frame`, `gltf_lifecycle`, `surface_input`, `gestures`, `curved_resize`, `resize_beam`, and others that load those files (`focus_interaction`, `workspace_regressions`, `hand_quality`, `mouse_gestures`, `diagnostics_geometry`, `native_updates`).

The user query asked to read `/home/eh930/.cache/fdwork/BRIEF.md` first. That file did not exist when the session started (the work directory was created at 17:16 on 24 December). The session proceeded from the user query, `AGENTS.md`, and `docs/xr-crash-routes.md`. `BRIEF.md` appeared later (mtime 24 December 22:48) and was read only while writing this handoff. The next agent must follow the brief exactly. Important brief rules the first session only partly had:

- Edit only `~/.cache/fdwork/desktop`. Never touch `~/project/apps/floatdesk` except that this handoff was requested there.
- Do not edit `docs/`, `AGENTS.md` or `README.md`. Report what they should say.
- Behavior stays the same apart from confirmed bug fixes. Keep native call order, effect keys, composition order, frame boundaries, journal lines, and log text that `scripts/` parses.
- When a declaration moves to a new file, add that file to every JVM check that needs it (`checks/kotlin_harness.py` joins whole files by name).
- Do not weaken checks. Stay inside the area. Keep names used outside the area unless they are misleading.
- Finish only when format leaves no changes, the client compiles, and related checks pass.
- Final report to the parent: at most 700 words.

Particular problems from the user query:

- Split `desktop/DesktopScene.kt` (~1210 lines) and `desktop/MonitorWarp.kt` (~980) into named pieces (output surface selection, curved surface creation, mesh submission, cutouts, input, publishing the submitted record) without changing effect keys, composition order or frame boundaries.
- Split `geometry/MonitorMesh.kt` (~1050) into mesh generation, projection, ray hits and foreground clearance if they are independent.
- Keep native rendering and pure state in separate files for `manipulation/GrabGuideRenderer.kt` (689) and `manipulation/GrabInteraction.kt` (653). `GrabTracking` must stay free of Compose state and of `SubmittedSurfaces`.
- Investigate compiler "Condition is always true/false" warnings in DesktopScene, GrabGuideRenderer and MonitorWarp. Run `~/.cache/fdwork/build.sh desktop :app:compileDebugKotlin --rerun-tasks` and read `~/.cache/fdwork/desktop-build.log`.
- `normalize4` appears used only by checks. Check, then decide.
- Vector and quaternion math should live in `geometry/PoseMath.kt` only.
- `scripts/check-native-wiring.py` must keep passing.
- Every document comment in geometry must name coordinate space and unit.
- Orientation independence: nothing may refer to gravity or a world vertical axis.
- Review for real bugs: division by zero, NaN, native resources without a journal line, producers/colliders on a retired surface, submitted records that disagree with what was submitted.

Crash-route document `docs/xr-crash-routes.md` was read completely. Native statement order must stay identical.

---

## 2. Files, functions and components investigated

### Read in full (original tree, before the incomplete rewrite)

Desktop: `DesktopScene.kt`, `MonitorWarp.kt`, `DesktopSurfaceInteraction.kt`, `DesktopTypingOverlay.kt`, `FocusOverlay.kt`, `FrozenMonitor.kt`, `MonitorSystemControls.kt`, `VideoOutputSize.kt`, `WorkspaceFocusFraming.kt`, `WorkspaceVideoOverlays.kt`.

Geometry: `MonitorMesh.kt` (1047), `PoseMath.kt` (110), `BoundedHistory.kt`, `FocusRect.kt`, `NativeHitPosition.kt`, `ResizeFrameGeometry.kt`, `SurfaceHit.kt`, `VideoGeometry.kt`.

Surface: `CurvedMonitorInput.kt`, `FrozenFrameGlb.kt`, `NativeJournal.kt`, `NativeMeshBudget.kt`, `NativeMonitorInput.kt`, `NativeNodeState.kt`, `NativeSurfaceResources.kt`, `NativeSurfaceSubmission.kt`, `NativeVideoSurface.kt`, `OwnedGltf.kt`, `PaneTextureInitialization.kt`, `RenderPolicy.kt`, `SceneConversions.kt`, `SubmittedDesktop.kt`, `SubmittedSurfaces.kt`, `SurfaceInput.kt`, `VideoSurfaceTransactions.kt`.

Manipulation: `GrabGuideRenderer.kt`, `GrabInteraction.kt`, `GrabGuide.kt`, `FollowLock.kt`, `LayoutGuideInk.kt`, `LayoutOrigin.kt`, `TwoHandManipulation.kt`, `WorkspaceDesktopGrab.kt`, `WorkspaceOriginInteraction.kt`, `WorldLayoutAxes.kt`.

Also: `scripts/check-native-wiring.py`, `checks/kotlin_harness.py`, the check files listed above, `DeskContent(` call site in `WorkspaceRuntime.kt` (~line 1763), `/tmp/fdtools/*` refactor helpers (`bytecode.py`, `bcnorm.py`, `tokens.py`, `dead.py`).

### Original `MonitorMesh.kt` layout (must be restored or finished)

Top-level declarations that lived in that one file:

| Lines (original) | Symbol | Role |
| --- | --- | --- |
| 7–18 | `viewHalfAngles`, `focusViewHalfAngles` | Focus/HUD angular bounds. Used by diagnostics and workspace placement. |
| 24–44 | `viewerInMonitor` | Desk-space point into monitor-local space. |
| 46–47 | `monitorProjectionCenter` | Flat UV to monitor-local center. |
| 50–68 | `desktopSphericalMesh` | Shared desktop sphere for presentation and layout footprint. |
| 71–639 | `class MonitorMesh` | Mesh generation, `project`/`unproject`, canvas bounds, retained-canvas reuse. |
| 645–677 | `meshRayHit` | Ray/triangle hit. |
| 680–699 | `monitorRayHit` | Visible-image ray hit. |
| 702–772 | `eventMatrixHit` | Native HitInfo matrix localization. |
| 778–920 | `class ViewProjection` | GPU lookup table. Used by media compositor, not by assigning `MonitorMesh.projection` in production. |
| 922–1020 | `InteractionPatch`, `interactionPatches` | Collider triangle frames. |
| 1026–1047 | `sphericalViewFocus` | Gaze direction to flat focus. |

`MonitorMesh.project` / `unproject` originally took `applyProjection: Boolean = true` and consulted `var projection: ViewProjection?`. Production never assigns `mesh.projection` (search found no assignment). `DesktopScene` calls `connection.projection(index, null)`, which clears the compositor lookup. The compositor still uses `ViewProjection` as a type (`VideoCompositorSmoke.java`, `media/H264.kt`, `media/VideoCompositor.kt`).

### Callers that currently fail to resolve (verified by search after the rewrite)

Missing from the working tree now:

- `viewerInMonitor` — `SurfaceHit.kt`, `DesktopSurfaceInteraction.kt`, many checks
- `monitorProjectionCenter` — `MonitorWarp.kt`, `layout/LayoutAdjustment.kt`
- `desktopSphericalMesh` — `MonitorWarp.kt`, `LayoutAdjustment.kt`, `focus_interaction.py`
- `viewHalfAngles` / `focusViewHalfAngles` — diagnostics, workspace placement, checks
- `meshRayHit`, `monitorRayHit`, `eventMatrixHit` — warp, cursor, pane, palm, desktop interaction, checks
- `ViewProjection` — media package and Java smoke test
- `InteractionPatch` / `interactionPatches` — `CurvedMonitorInput.kt`, `dynamic_projection.py`
- `sphericalViewFocus` — `MonitorWarp.kt`, `WindowMagnification.kt`, checks
- `normalize4` — only `gestures.py` and `focus_interaction.py` (production never called it)

---

## 3. Architectural findings and dependencies

Verified from reading:

- `DeskContent` in `DesktopScene.kt` owns the per-monitor Compose loop. For each usable placement it `remember`s `MonitorWarp`, `PaneCornerResize`, gesture state, and runs a `LaunchedEffect(index, session)` frame loop (~20 ms, 100 ms when paused). Native work in that loop, in order: settle presentation ticket; hide if display controls are open; skip if not rendering; `warp.update` (shape/mesh); frozen-monitor update; angular one-hand drag; corner resize; pointer mesh publication; bind `warp.outputSurface`; journal presentation; publish or withdraw `SubmittedSurfaces`; refresh output if quality size changed; `warp.syncCurvedInput`.
- Curved video is a separate `SurfaceEntity` owned by `MonitorWarp`. The Compose `SpatialExternalSurface` stays the flat input owner. `needsCurvedSurface` is `retainedCurved == null`. First curved shape creates the canvas inside `curvedLifecycle.allocate`; later shapes call `applyShape`. Creation already submits the initial mesh; the code comments that it must not immediately replace it.
- Shape submission is gated: if a surface ticket is held, `submitShape` returns false. Flat or already-curved updates require `videoSurfaceTransactions.isIdle`. First curved allocation acquires a presentation ticket, journals `queued`/`started`, and cancels the ticket if submission never starts.
- `MonitorWarp.close` retires through `NativeSurfaceLifecycle.retire`: detach producer, detach input, then unparent geometry. Retirement can be queued via `retireSurface`.
- `syncCurvedInput` is suspend. After `CurvedMonitorInput.create` it re-checks `input !== owner || live !== target || mesh !== sphere` and closes the late collider. The monitor_warp check covers this.
- `GrabTracking` is already a plain class: points, pinched, paneGuides, desktopSphereRadius, pointerHeld, unitsPerMeter, nowMs, corner-allocation pacing. No Compose, no `SubmittedSurfaces`.
- `TwoHandState` (in `GrabInteraction.kt`) uses `var engaged by mutableStateOf(false)`. That is Compose state on the two-hand controller, not on `GrabTracking`.
- Native rendering (`GrabGuideRenderer`) and grab state (`GrabInteraction`) are already separate files. The remaining work is length, comments, and the always-false condition.
- `MonitorSystemControls` has no production caller in `app/src`. `dead.py` reported it as checks-only (`curved_resize.py`). Do not delete it without a whole-copy search that includes checks; the brief forbids removing check-only production types without that proof, and the check still compiles it.
- JVM checks join files by **file name only**, so a new geometry file must be added to every check that currently loads `MonitorMesh.kt` and needs the moved symbols.
- `check-native-wiring.py` currently only guards `WindowMagnifierPanel` shape assignment and hand-joint snapshot coverage. It does not parse DesktopScene/MonitorWarp. It still must pass.
- Original `PoseMath.kt` imported `dev.floatdesk.client.surface.dot` (the `Vector3` overload) and never used it. The rewrite dropped that import.
- Geometry comments in the original files mostly did **not** name coordinate space and unit. The brief requires that for every geometry document comment.
- Orientation: `VideoGeometry.foregroundCutout` builds a local basis with `floatArrayOf(0f, 1f, 0f)` or `floatArrayOf(1f, 0f, 0f)` as a helper axis. That is monitor-local +Y / +X, not gravity. `LayoutGuideInk.layoutOriginSphereGeometry` uses `y = cos(phi)` as a unit-sphere parameterization. `flatResizeFrame` tests `eye[2] > .1f`, which is monitor-local front, not world vertical. No gravity or world-up reference was found in the four packages. The rewritten `PoseMath` comment states that no axis is special; that comment is accurate for the math helpers.

Native crash constraints that any split must preserve (from crash routes and code):

- Journal every native create/shape/size/visibility/producer/collider/release **before** the call.
- Do not create, replace or retire more than one native surface in the same frame.
- Do not attach a producer or collider before texture init has settled (`NativeSurfaceLifecycle`).
- Keep mesh upload buffers (`RetainedSurfaceShapes`).
- Collider creation can suspend; a newer resize may arrive meanwhile (`DesktopScene` comment around `nativeGeometryPending`).
- Presented geometry is what input and publication must use (`submittedSurfaces.desktop(index)` for cutouts).

---

## 4. Bugs, regressions and inconsistencies

### Confirmed in the original code (not fixed)

These were identified from reading. None were patched. The brief says a bug is confirmed only when code, a test, or the requirements show wrong behavior. Treat the items below as **candidates**: the next agent should confirm each before changing behavior.

1. **Always-true / always-false compiler warnings** (verified by the baseline compile of the original tree):

   - `desktop/DesktopScene.kt:879:37` `Condition is always 'true'`. Context: `mapping != null && outputForPublication != null`. `mapping` is `outputForPublication?.let { connection.desktopPresentation(...) }`, so if `mapping != null` then `outputForPublication` is already non-null. Leftover redundant check, not a logic error.
   - `desktop/MonitorWarp.kt:803:17` `Condition is always 'false'`. Context: `changed` includes `previous?.center?.contentEquals(center) != true` and later `previous == null`. When `previous` is null, the earlier clause is already true, so `previous == null` is only evaluated when `previous` is non-null, hence always false. The later lines `previous.width` rely on that `|| previous == null` for a smart cast. Removing it without rewriting the block would be a compile error. Leftover, but load-bearing for the smart cast.
   - `manipulation/GrabGuideRenderer.kt:73:33` `Condition is always 'false'`. `hitGuide = guide?.foreground(...)`. `LayoutOriginGuide.foreground` returns non-null `LayoutOriginGuide`. So `hitGuide == null` iff `guide == null`, and `guide == null` is never evaluated as true after `hitGuide == null` is false. Leftover redundant check.

2. **`normalize4`**: production search found no caller. Checks `gestures.py` and `focus_interaction.py` call it. The brief says prove unused over the whole copy including checks before removing. Decision implied by the brief: **keep `normalize4`**, or keep it and document that only checks use it. The rewrite deleted it; that will fail those checks even after the rest of the split is finished.

3. **`CurvedMonitorInput.create` pointer attach is not journaled.** After journaling collider attach, the code does `check(created.addComponent(pointer))` with no `NativeJournal.native(..., "pointer-attach", ...)`. Flat monitor pointer attach in `MonitorWarp.attach` is journaled. This is a journal gap, not proven as a crash cause.

4. **`GrabGuideRenderer.close`**: origin collider/sphere `setEnabled(false)` and `parent = null`, guide-group `dispose()`, and aim-beam `parent = null` / `dispose()` are not individually journaled. A summary `dispose target=all` is recorded first. Crash routes asked for a journal line before each native call. Suspected gap.

5. **`FrozenMonitor.update`** sets `entity.parent` and `entity.setPose` with no journal line. Visibility changes are journaled via `noteEnabled`.

6. **`MonitorWarp`**: `target.mediaBlendingMode = OPAQUE` on attach, and `created.setScale(original.getScale())` after curved create, are not journaled. Shape create and pointer attach are.

7. **`qualityReferences`**: written in `DesktopScene` and removed in `PointerControl.clearMonitor`, but no read was found in the client. `dead.py` did not flag the map itself. Unverified whether something outside the searched paths reads it. Do not remove without a wider search.

8. **`MonitorMesh.projection` / `applyProjection`**: production never assigns the field. The GPU path lives on the compositor. The field and parameter may be dead on the mesh, but `ViewProjection` the class is not dead. Do not delete `ViewProjection`.

### Introduced by the incomplete rewrite (verified)

9. **Working copy does not compile.** `MonitorMesh.kt` no longer defines the top-level symbols in section 2. `PoseMath.kt` no longer defines `normalize4`.

10. **`project` / `unproject` signatures changed.** Original: `project(flat, applyProjection = true, onTriangles = false)` and `unproject(hit, applyProjection = true)`, applying `ViewProjection` when set. Current: `project(flat, onTriangles = false)` and `unproject(hit)`. Even if nothing assigns `projection` today, this is a behavior/API change and will break any caller that passed `applyProjection` by name. Original `ViewProjection.create` called `mesh.project(..., false)`.

11. **Minimum-radius NaN guard changed.** Original (`MonitorMesh.kt` init):

    ```
    if (inner in 0f..<minimumGeometryRadius && inner > 0f)
    ```

    `NaN in 0f..<x` is false, so a NaN inner radius did not scale the mesh. Current `pushOutsideMinimumRadius`:

    ```
    if (inner <= 0f || inner >= minimumGeometryRadius) return
    ```

    For NaN, both comparisons are false, so the rewrite **would** scale by `minimumGeometryRadius / NaN` and poison positions. The previous session noticed this and started a fix; the fix was not applied. Restore the original condition (or an equivalent that rejects non-finite `inner`).

12. **Math substitutions may not be bit-identical.** Original `unproject` / `meshRayHit` / `ViewProjection` / `interactionPatches` used local `dot`/`cross`/`unit` with mixed float and double sums. The rewrite uses `wideLength` (`sumOf` of squares in double) in `project`. That matches the original `project` length line. Other substitutions were not finished and were not compared. The session planned a bytecode comparison against `/tmp/fdesk/bc-old` and never ran it after the rewrite.

### Suspected, not confirmed (do not "fix" without a failing case)

- `clippedVideoGeometry` splits with `f = da / (da - db)`. The sign-change guard should keep `da != db`, but coincident values were not tested.
- `MonitorMesh.project` divides by grid cell width. `sourceGrid` coerces interior samples to `[0, 1]`; coincident adjacent samples would divide by zero. Not reproduced.
- `interactionPatches` `unit()` divides by length with no zero check. Degenerate triangles were not tested.
- `ViewProjection.source` divides by rect width/height. Degenerate bounds were not tested.
- `foregroundCutout` returns null when a hull edge is degenerate (`unit` fails). Callers treat that as no cutout.
- Submitted desktop record: `warp.submittedGeometry()` reports current `mesh`/`flatWidth`/`flatHeight` and the live input pose. The monitor_warp check requires that a refused `submitShape` leaves the previous mesh published. That is intentional. Publication also requires `connection.desktopPresentation` mapping; without it the desktop is withdrawn. Not re-verified after any edit.

---

## 5. Proposed solutions and rationale

These were the intended plan. Only the first geometry rewrite was started.

1. **Restore a compiling tree first.** Either `git checkout --` the two modified files, or copy originals from `/tmp/fdesk/old/client/android-xr/app/src/main/java/dev/floatdesk/client/geometry/` (that snapshot was taken from `git archive HEAD` before edits). `/tmp/fdesk/old` may not survive a reboot; `git show HEAD:path` is the durable source.

2. **Split `MonitorMesh.kt` by responsibility**, keeping file names stable where checks load them:
   - Keep `MonitorMesh.kt` as the mesh class (generation, `project`/`unproject`, canvas bounds, retained canvas). Target under ~600 lines; the unfinished rewrite is 657 and still needs the original `applyProjection` behavior if that path is kept.
   - Move ray hits (`meshRayHit`, `monitorRayHit`, `eventMatrixHit`) to something like `MonitorRayHit.kt`.
   - Move `ViewProjection` to `ViewProjection.kt` (media and the Java smoke test import the class; package stays `geometry`).
   - Move `interactionPatches` to `InteractionPatches.kt` or keep them next to the mesh if the collider path is not independent.
   - Move `viewerInMonitor`, `monitorProjectionCenter`, `desktopSphericalMesh`, `sphericalViewFocus`, `viewHalfAngles` to small files named for the main function, or leave the view-angle helpers with the mesh only if that stays cohesive.
   - Add every new file name to each check that needs those symbols. Checks load by file name, not package.

3. **Keep `normalize4`** in `PoseMath.kt` because checks call it. Document that production does not.

4. **Replace local vector copies** in geometry (`MonitorMesh` original local `cross`/`dot`, `VideoGeometry` local `cross`/`dot`/`unit`, `ResizeFrameGeometry` local `dot`, `interactionPatches` local `sub`/`dot`/`cross`/`unit`/`quaternion`) with `PoseMath` helpers **only when the numeric result stays the same**. Several local dots sum in double; `PoseMath.dot` sums in float. Use `wideDot` for those, or leave a local helper if identity cannot be shown. Do not change float vs double summation as a drive-by.

5. **Split `DesktopScene.kt` and `MonitorWarp.kt` by moving whole blocks**, not by rewriting the frame loop. Extract composables/effects only if keys, composition order, and which state is read stay the same. Prefer private methods on `MonitorWarp` for output selection, curved create, shape submit, cutout shape, input listener, and submitted-record publication. The input listener inside `attach` is ~230 lines and is the main candidate.

6. **Leave GrabGuideRenderer / GrabInteraction file split as is** (already separate). Shorten long functions. Keep `GrabTracking` free of Compose and `SubmittedSurfaces`. Do not move `TwoHandState.engaged` off Compose without checking recomposition; that is a behavior risk.

7. **Warnings:** treat all three as leftover redundant conditions. Removing them is allowed only if smart casts and short-circuit behavior stay the same. For MonitorWarp, rewrite the `changed` predicate so `previous` is smart-cast without a dead `previous == null` clause.

8. **Journal gaps:** add missing journal lines only if the brief's "fix confirmed bugs" bar is met. A missing journal line is a crash-route requirement. Prefer adding the line immediately before the existing native call, without reordering calls.

9. **Do not change** gesture thresholds, settle intervals (300 ms), presentation timeout (1500 ms), cutout refresh (120 ms), grab projection interval (100 ms), or geometry intervals (80 / 180 ms).

---

## 6. Changes already implemented

Only two files differ from `base`:

```
M client/android-xr/app/src/main/java/dev/floatdesk/client/geometry/MonitorMesh.kt
M client/android-xr/app/src/main/java/dev/floatdesk/client/geometry/PoseMath.kt
```

`git diff --stat`: 419 insertions, 791 deletions.

### `PoseMath.kt` (128 lines, rewritten)

- Added a file comment: vectors `[x,y,z]`, quaternions `[x,y,z,w]`, space-independent, no gravity/vertical.
- Added KDoc with coordinate-space notes on `screenLocal`, `transformPoint`, `rotateVector`, `quaternionBetween`, `multiplyQuaternion`, `normalize3`.
- Added `wideDot` and `wideLength` (double-precision sums).
- **Removed `normalize4`.** Checks still call it.
- Dropped unused `import dev.floatdesk.client.surface.dot`.
- Existing function bodies otherwise match the original.

### `MonitorMesh.kt` (657 lines, rewritten, incomplete)

- File now contains only `class MonitorMesh` plus private helpers `gridCell` and `equalEdgeQuarter`.
- Init split into `fillPlane`, `fillEqualEdgeSphere`, `turnFrameToFocus`, `fillGeodesicSphere`, `fillIndices`, `pushOutsideMinimumRadius`, `followCanvasCrop`, `followScaledCanvas`.
- `unproject` split into `nearestVertex` and `flatPointOnTriangle`.
- KDoc added for the class, fields and methods, naming monitor-local space, image UV, and scene units.
- **All original top-level functions and `ViewProjection` / `InteractionPatch` were deleted and not written elsewhere.**
- **`applyProjection` and `var projection` were removed.**
- **Minimum-radius guard no longer matches the original for NaN** (section 4, item 11).

No other source file was modified. No new files were created in the working copy. No check files were updated. Format was not run. The client was not rebuilt after these edits.

Original sources remain available at:

- `git -C /home/eh930/.cache/fdwork/desktop show HEAD:client/android-xr/app/src/main/java/dev/floatdesk/client/geometry/MonitorMesh.kt`
- same for `PoseMath.kt`
- snapshot: `/tmp/fdesk/old/` (created with `git archive HEAD`)
- baseline bytecode dumps: `/tmp/fdesk/bc-old` (511 classes, from the pre-edit debug compile)

---

## 7. Partially implemented or unverified changes

- Geometry split: started, not finished, not compiled, not checked.
- PoseMath documentation and `wideDot`/`wideLength`: written, not compiled, not compared for bytecode identity.
- DesktopScene / MonitorWarp / GrabGuideRenderer / GrabInteraction splits: **not started**.
- Warning cleanup: **not started**.
- Local math consolidation: **not started** (rewrite of MonitorMesh began using `cross3` / `wideDot` / `wideLength` inside the class).
- Journal-gap fixes: **not started**.
- Geometry KDoc for the rest of the package (`VideoGeometry`, `ResizeFrameGeometry`, `SurfaceHit`, `FocusRect`, `NativeHitPosition`, `BoundedHistory`): **not started**.
- `fmt.sh desktop`: **not run** after edits.

---

## 8. Tests performed and their results

All of these ran on the **original** tree, before the geometry rewrite. They were run outside the sandbox.

| Command | Result |
| --- | --- |
| `~/.cache/fdwork/build.sh desktop :app:compileDebugKotlin --rerun-tasks` | `BUILD SUCCESSFUL` in 21s. Log: `~/.cache/fdwork/desktop-build.log`. |
| Warnings in that log (area-relevant) | `DesktopScene.kt:879` always true; `MonitorWarp.kt:803` always false; `GrabGuideRenderer.kt:73` always false. Also deprecation warnings on `dispose()` in `MonitorSystemControls.kt` and `CurvedMonitorInput.kt`. Other warnings are outside this area (`WorkspaceRuntime`, `WindowToolbarState`). |
| `~/.cache/fdwork/check.sh desktop` | **30 passed, 0 failed.** Full list in `~/.cache/fdwork/desktop-checks/all.txt`. |
| `python3 scripts/check-native-wiring.py` | `PASS native video ownership and required hand-joint coverage` |
| `python3 /tmp/fdtools/dead.py ...` | Flagged `normalize4` (checks only), `MonitorSystemControls` (checks only), and items outside this area (`memoryBytes`, `onBasePresented`, `assigned`, `producerGeneration`). |

**Not run after the rewrite:** compile, JVM checks, native wiring, format, bytecode compare.

Headset / adb / integration group: not run (brief forbids them).

---

## 9. Outstanding investigations and implementation tasks

Priority order for the next agent:

1. **Make the copy compile again.** Restore original `MonitorMesh.kt` and `PoseMath.kt`, or finish the split by writing the missing files from the originals and restoring `normalize4`, `applyProjection`, and the original minimum-radius condition.
2. Re-run compile and the geometry-related checks before any further split.
3. Finish the `MonitorMesh.kt` split and update every check's `production(...)` list.
4. Document every geometry declaration with coordinate space and unit.
5. Investigate and, if the brief allows, clean the three always-true/false warnings without changing smart-cast behavior.
6. Split `MonitorWarp.kt` and `DesktopScene.kt` by moving whole blocks; keep native statement order, effect keys, and frame boundaries.
7. Shorten `GrabGuideRenderer` and `GrabInteraction` without mixing rendering and state, and without putting Compose or `SubmittedSurfaces` on `GrabTracking`.
8. Decide journal gaps (section 4 items 3–6). Add lines only immediately before the existing calls.
9. Consolidate local vector math into `PoseMath` only where results stay identical.
10. Search again for `qualityReferences` readers and `MonitorMesh.projection` assignments before removing anything.
11. Run `fmt.sh`, full `check.sh`, compile, and `check-native-wiring.py`. Read the full diff.
12. Write the parent's 700-word report. List doc corrections separately; do not edit docs.

Doc notes the integrator may want (do not edit docs):

- Crash-route and architecture docs still use older flat file paths; the brief says the integrator is rewriting them.
- `MonitorSystemControls` is still compiled by `curved_resize.py` but has no production caller.
- `normalize4` is check-only.

---

## 10. Approaches attempted and abandoned

- **Waiting for `BRIEF.md`.** The file was missing at session start. The session searched the work directory, sibling copies, and agent transcripts, then continued from the user query. Abandoned because the assignment text was already specific. The brief later appeared; the next agent should follow it, including the no-docs-edits and 700-word report rules.
- **Rewriting `MonitorMesh.kt` in one Write before extracting the other declarations.** This deleted live APIs. Abandoned in effect by the interruption. Do not repeat: extract first, or keep the original file until the new files exist.
- **Bytecode comparison** (`/tmp/fdtools/bytecode.py` and `bcnorm.py`) was prepared (baseline dumps in `/tmp/fdesk/bc-old`) but never run on the rewrite.
- **No headset verification** was attempted.

---

## 11. Exact interruption point

Timeline (24 December 2026, Europe/Oslo, unless noted):

1. Session started ~17:17. Brief missing. Crash routes and area sources read. Baseline compile, 30 checks, and native wiring passed.
2. Geometry rewrite planned: document PoseMath, split MonitorMesh, then compare bytecode.
3. `PoseMath.kt` and `MonitorMesh.kt` were written (mtimes 24 December 22:49).
4. The session noticed the NaN minimum-radius deviation and issued a Shell to fix it. That command was interrupted before it completed. The current file still has the new guard (`inner <= 0f || inner >= minimumGeometryRadius`).
5. The usage limit then stopped the session. No further source edits happened.
6. This handoff was written on 25 December 2026 after re-reading the working copy, the brief, and the original snapshots.

At interruption, the next intended action was: restore the original minimum-radius condition, then write the extracted geometry files that the rewrite had dropped.

---

## 12. Prioritized remaining actions

1. Restore compilability: original geometry files from git, or complete the split without dropping symbols.
2. Restore `normalize4`, `applyProjection`/`projection` (unless a whole-copy proof shows they can go, which checks currently prevent), and the original `inner in 0f..<minimumGeometryRadius && inner > 0f` guard.
3. Compile and run `dynamic_projection`, `surface_input`, `monitor_warp`, `gestures`, `curved_resize`, `resize_beam`, `focus_interaction`.
4. Finish geometry file split and check-list updates.
5. Add geometry KDoc with space and unit.
6. Split DesktopScene and MonitorWarp without changing native order or Compose keys.
7. Resolve the three compiler warnings as leftover conditions.
8. Review journal gaps and confirmed numeric bugs; fix only confirmed ones and add checks.
9. Format, full checks, wiring script, read the diff, write the 700-word parent report.

Do not commit unless asked. Do not touch the live repository sources. The incomplete rewrite must not be merged.
