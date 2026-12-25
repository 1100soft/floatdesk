# Handoff: `pane` refactor area (client packages pane, cursor, toolbar, layout, palm)

Written 25 December 2026, 01:40, after the session was cut off by a usage limit. The previous session
was a subagent working for the integrator described in `/home/eh930/.cache/fdwork/BRIEF.md`.

## 0. State of the working copy right now

- Working copy: `/home/eh930/.cache/fdwork/pane`. Tag `base` = commit `1a8adcd`.
- `git status --short` is empty. **No source file has been edited.** Every `StrReplace` attempted at the
  end of the session was rejected or aborted, and a later check confirmed that none of them landed.
- The baseline was taken on the untouched copy: `fmt.sh pane` left 0 changes, `build.sh pane
  :app:compileDebugKotlin --rerun-tasks` succeeded, and all 30 JVM checks passed (`check.sh pane`,
  results in `~/.cache/fdwork/pane-checks/all.txt`). `check-native-wiring.py` also passed in turn 1.
- Nothing has been committed in the copy.

## 1. Assignment and scope

Refactor one area of Floatdesk so that a person can understand, navigate, change and debug it, with
behavior unchanged apart from confirmed bug fixes. Read `BRIEF.md` in full first; it is binding.

- Area: `client/android-xr/app/src/main/java/dev/floatdesk/client/{pane,cursor,toolbar,layout,palm}/**`
  plus the checks that load those files.
- Named problems: split `pane/WindowMagnifierPanel.kt` (1659 lines, one `LaunchedEffect` of about 700
  lines) without changing effect keys, awaits or frame boundaries; `scripts/check-native-wiring.py` must
  keep passing and `WindowMagnifierPanel` must not assign the native video shape itself. Split
  `pane/WindowMagnification.kt` (1160) by responsibility into files the JVM checks can compile. Apply the
  same judgement to `pane/PaneCornerResize.kt` (707), `layout/LayoutAdjustment.kt` (693),
  `palm/PalmMenu.kt` (576), `toolbar/WindowActionsMenu.kt` (488), `cursor/CursorTopology.kt` (359).
  Decide whether `SubmittedPane.producerGeneration` can go. Explain the always-true warning in
  `toolbar/WindowToolbarState.kt`. Put pane keys in one small file with identical key text. Make the five
  pane composables follow one pattern and parameter naming. Review for stale pane keys, state that
  survives a slot's window change, NaN or zero sizes, and callbacks after retirement.
- Magnifier surfaces are crash-sensitive: native statement order must stay identical.

### Owner decisions (turn 2, binding)

1. Shell popup foreground fit: **fix**. The 24 December fixed-depth rule covers objects the wearer places
   (magnifiers, desktop reference, panels). Popups are transient UI and must clear every magnifier,
   reference and panel canvas they overlap. Make the distinction explicit instead of relying on `fixed`,
   and do not change the depth of authored objects.
2. Companion depth scale forced to 1: **do not change**. Report it with file and line; it needs a headset.
3. Hover and moving state left under the old window's key: **fix**, so cleanup uses the key that was
   registered.
4. Shell slots assigned by list position: **do not change**. Report it with a proposed fix.
5. Zero-sized popups: reject invalid sizes before they reach `MonitorMesh`. Another agent is restructuring
   `net/WindowCapturePool.kt`, so put the guard in this area.
6. Remove `producerGeneration`. Its declaration is in `surface/SubmittedSurfaces.kt`, outside the area, so
   keep the edit minimal and list it. Update the two checks that pass it by position.
7. Remove the redundant null check in `WindowToolbarState.kt`.
8. Pane keys, including the `system:`/`shell:` conversion, go in one small file; key strings unchanged.
9. Stay out of `desktop`, `geometry`, `surface` and `manipulation` apart from such minimal edits.
10. Keep each fix separate from the splits in the report, with a regression test where the JVM can run it.
11. Finish with the report the brief asks for (at most 700 words, the listed sections).

### Working rules that matter most

- Edit only in the copy. Never touch `~/project/apps/floatdesk` (the one exception: this handoff file,
  which the owner asked for). Commit freely in the copy, never push, never `git stash`.
- Run every command with `required_permissions: ["all"]`; the sandbox cannot write `~/.cache/fdwork`.
- Tools: `~/.cache/fdwork/build.sh pane [tasks]`, `~/.cache/fdwork/check.sh pane [names]` (all 30 take
  3–8 minutes depending on load), `~/.cache/fdwork/fmt.sh pane`, `python3 scripts/check-native-wiring.py`.
- Never use adb, never stop processes by name, never run the integration group.
- Do not edit `docs/`, `AGENTS.md` or `README.md`; report what they should say.
- JVM checks join whole production files into one package-less Kotlin file and drop Android and app
  imports. Top-level names (even `private`) must not collide across joined files; pure logic must not
  mention Android types without substitutes; every new file must be added to the `production(...)` list of
  each check that needs it. The focus check's `main` is near the JVM method size limit, so new tests go in
  separate `internal fun checkX()` functions called from `main`.
- Comments describe the code as it is; no history words ("moved from", "now", "previously"), no task
  numbers. ktfmt, explicit imports, no wildcards, `internal`/`private` by default.

## 2. Files investigated

All read at least once (line numbers below are from `base`):

- `pane/`: `WindowMagnifierPanel.kt`, `WindowMagnification.kt`, `PaneCornerResize.kt`,
  `WorkspaceShellPanels.kt`, `WorkspaceCompanionPanes.kt`, `WorkspaceFixedMagnifiers.kt`,
  `WorkspaceReferencePane.kt`, `MagnifierResources.kt`, `NativePaneReuse.kt`, `RetainedPaneAperture.kt`,
  `CompanionPanePlacement.kt`, `MagnifierContacts.kt`, `ShellPanelPlacement.kt`, `PaneFirstFrame.kt`,
  `MagnifierPointerRouting.kt`, `WorkspaceWindowSelection.kt`, `InPlaceWindowDetail.kt`.
- `cursor/CursorTopology.kt`, `cursor/WorkspaceCursorPublication.kt`; `toolbar/*`; `layout/*`; `palm/*`.
- Outside the area, read only: `WorkspaceRuntime.kt` (magnifier composition, `fixedEditing`, drag
  preview), `input/WindowInteraction.kt` (drag proxy pane), `manipulation/TwoHandManipulation.kt`,
  `surface/SubmittedSurfaces.kt`, `net/WindowCapturePool.kt` (popup decode), `geometry/MonitorMesh.kt`.
- Checks: `focus_interaction.py`, `magnifier_transition.py`, `curved_resize.py`,
  `native_surface_lifecycle.py`, `gestures.py`, `hand_quality.py`, `kotlin_harness.py`.
- Docs: `docs/xr-crash-routes.md`, `docs/xr-regression-requirements.md`, `docs/architecture.md`,
  `docs/open-issues.md`, `AGENTS.md`.

## 3. Architectural findings (verified by reading unless marked)

### Pane composition and keys
- Five composables call `WindowMagnifierPanel`: `WorkspaceFixedMagnifiers` (topologyKey = record id),
  `WorkspaceReferencePane` (`"reference"`, desktop mirror), `WorkspaceShellPanels` (`"shell:${live.id}"`),
  `WorkspaceCompanionPanes` (`"menu:${childId}:$rootKey"`), and `WorkspaceRuntime.kt` ~1982 (drag preview,
  `"window-drag-preview"`, `foregroundOwnerKey = "reference"`, `projectFrame = false`).
- Key strings in use: `menu:<childId>:<rootKey>` (built `WorkspaceCompanionPanes:122`, parsed
  `ToolbarHover:27-31`, `MagnifierContacts:77,104`, `WorkspaceLayoutCommands:51`); `popup:<ownerKey>:<slot>`
  (hover name when a slot has no popup, `WorkspaceCompanionPanes:121`); `system:<id>` for hover and
  editing (`WorkspaceShellPanels:179`, `WorkspaceRuntime:1964-1966`) converted to `shell:<id>` in
  `MagnifierContacts.paneKey:50`; `detached:<menuKey>`; `reference`; fallback `window:<id>` in
  `WindowMagnifierPanel` (journal key, log lines, two-hand target key); placement keys
  `panel:<output>:<edge>` (`panelPlacementKey`, parsed by `panelSide`).
- `WorkspaceRuntime.kt` (outside the area) builds `system:` and `reference` keys itself; leave those.

### Which panes are `fixed`
- `fixedMagnifier` (`WindowMagnification.kt:553`) and `stickyMagnifier` (`:1064`) always set `fixed = true`.
  Shell panels and shell popups use one or the other. The drag proxy pane is built with `fixed = true` in
  `input/WindowInteraction.kt:439`. So every pane that reaches `WindowMagnifierPanel` in production is
  `fixed`, and the non-fixed branches in the panel are reachable only from checks or future callers.
  (Inference from the call sites listed; not proven by execution.)

### The foreground fit regression (commit `c0358d8`, "Checkpoint XR stability, window grab, and host recovery")
`git show c0358d8` on `WindowMagnifierPanel.kt` added these `fixed` shortcuts:
- `fitForeground`: `frame.fixed -> frame` as the first branch (now line 218), ahead of
  `below.isNotEmpty()` and `owner != null`.
- `requestPlacement`: `companionOwnerId != null || frame.fixed -> frame` (line 238).
- initial presentation scale `if (requested.fixed) 1f` (line 801).
- frame loop `layerScale`: `target.fixed -> 1f` (line 1410).
- frame loop `actualPose`: `target.fixed -> presented.pose` (line 1461).

Because shell popups are `fixed`, their `foregroundBelowKeys` (built in `WorkspaceShellPanels:212-218`:
fixed magnifier ids + `"reference"` + `shell:<panel id>`) never take effect. Before the commit, popups went
through `foregroundMagnifierPopup`, then for curved panes `retainedPaneDepthScale` +
`aimRetainedPaneSphere`, and for flat panes `layerScale = presented.width / target.width`.

The requirements say: "Transient popups may use their separate foreground fit policy" and "The launcher
and other shell popups clear the submitted magnifier and panel canvases while preserving their apparent
placement and size."

The drag preview (`WorkspaceRuntime.kt` ~1982, `foregroundOwnerKey = "reference"`) is bypassed the same way.

Shell popups and the drag preview pass no `savedPaneSize` and no `companionOwnerId`, so `sphericalFit` is
false and `baseCanvas` is null; for a curved popup `nativeSphere` in the loop is `target.mesh`.

### Companion panes
- Companions pass `companionOwnerId` and neither foreground parameter. They are `fixed`, so they get scale
  1 and `presented.pose`. The owner decided this stays as it is.

### Shell slots (`WorkspaceShellPanels.kt`)
- Lines 47-58: `shellRows` sorted panels first then by id; `shellSlots` only grows; slot `i` shows
  `shellRows[i]`; `key("system-slot", slot)`. When a slot's window changes from A to B directly, `live.id`
  changes.
- `DisposableEffect(live.id)` (line 156) only does `systemRuntime.remove(live.id)`.
- Hover is registered as `"system:${live.id}"` (line 179); `onMoving(live.id, …)` (line 200) feeds
  `fixedEditing` in `WorkspaceRuntime` (`"system:$id"`, `magnifierMoving = fixedEditing.isNotEmpty()`).
- `WindowMagnifierPanel`'s `DisposableEffect(resources)` cleanup (lines 138-149) and the effect `finally`
  call `hoverNow`/`movingNow`, which are `rememberUpdatedState`, so they run the **newest** callbacks (B's).
  A's hover entry and `system:A` in `fixedEditing` stay behind; `magnifierMoving` then stays true and
  blocks layout commands.
- `WorkspaceCompanionPanes:123-131` already clears its own key on dispose.

### Zero-sized popups
- `net/WindowCapturePool.kt:180-191` decodes popup `width`/`height` with no validation.
- `childPaneOrder` (`WindowMagnification.kt:275`) is the only path from popups to companion placement;
  `WorkspaceCompanionPanes:60-66` filters its result.
- `stickyMagnifier` computes `width = popup.width * sx * ratio`; a zero popup gives zero size, and
  `MonitorMesh` init (`geometry/MonitorMesh.kt:224`) requires width and height > 0, so composition throws.
- `WindowMagnifierPanel:195-199` already refuses to start for `sourceWidth/Height <= 0`, but the mesh is
  built earlier, during composition.
- It is not known whether the host ever sends a zero-sized popup.

### `producerGeneration`
- Declared `surface/SubmittedSurfaces.kt:13`. Written in `WindowMagnifierPanel:922` (`generation`). Never
  read by name anywhere. It only takes part in `SubmittedPane` equality, which
  `SubmittedSurfaces.update` uses to decide whether to call `onGeometryChanged`.
- A pane is always withdrawn in the effect's `finally` (line 1626) before `resources.generation++`
  (line 1632), so the next publication starts from no previous entry and the revision fires anyway.
- Passed by position in checks: `focus_interaction.py` lines 182, 188, 666, 1212, 1255, 1268;
  `magnifier_transition.py:137`. The log text `producer_generation=$generation` (line 941) must stay.

### `WindowToolbarState.kt:199`
- `if (mesh != null && owner != null)`: `mesh` is `owner?.mesh?.takeUnless { it.planar }`, so
  `owner != null` is always true. Leftover, not a logic error. The compiler warns about it.

### Unused code
- A scan of every declaration in the five packages against `client/` and `scripts/` found only the local
  `assigned` in `WorkspaceCompanionPanes.kt` used once. `cursorPatches`' `divisions` parameter is used
  (`WorkspaceCursorPublication.kt:89` passes 1). `PalmControls`' `modePanel` is used (`DesktopScene.kt:345`).
  `retainedDesktopClearanceScale` is used by the panel and by `focus_interaction.py`.
- `MagnifierRayDrag.move` binds `val window = start` and never uses it (`WindowMagnification.kt:891`).
- `MagnifierRayDrag`'s KDoc ("Captured native DOWN/MOVE/UP rays…", line 814) sits on `lateralHandDelta`.

### Check constraints
- `curved_resize.py` asserts the text `video.transformPoseTo(pose, parent)` is in `PaneCornerResize.kt`.
- `native_surface_lifecycle.py` compiles `MagnifierResources.kt` whole with substitutes; new types it uses
  need substitutes there.
- `magnifier_transition.py` compiles `NativePaneReuse.kt` with a stub `MagnifiedWindow`.
- `focus_interaction.py` compiles `WindowMagnification.kt`, `LayoutAdjustment.kt`, `WindowToolbarState.kt`,
  `WindowMenuLayout.kt`, `CursorTopology.kt`, `MagnifierContacts.kt`, `NativePaneReuse.kt`,
  `RetainedPaneAperture.kt`, `CompanionPanePlacement.kt`, `MagnifierPointerRouting.kt`,
  `ShellPanelPlacement.kt`, `SupportResetInputs.kt`, `ToolbarAnchor.kt`, `WorkspaceWindowSelection.kt`,
  `ToolbarHover.kt`, `ToolbarCommands.kt` and others.
- `scripts/check-native-wiring.py` greps `\bentity\s*\.\s*shape\s*=` in `pane/WindowMagnifierPanel.kt`.
- Wildcard imports to expand: `WindowMagnifierPanel`, `PaneCornerResize`, `InPlaceWindowDetail`,
  `WorkspaceCompanionPanes`, `WorkspaceShellPanels`, `WindowMagnification` (`kotlin.math.*`),
  `WorkspaceToolbarUi`, `WindowActionsMenu`.

## 4. Bugs and inconsistencies

### Confirmed, to fix (owner approved)
1. **Shell popups and the drag preview skip the foreground fit.** Cause: the `fixed` shortcuts from
   `c0358d8` (section 3). Effect: transient popups can sit behind or inside magnifier, reference and panel
   canvases, against the requirements. Sites: `WindowMagnifierPanel.kt` 218, 238, 801, 1410, 1461.
2. **Shell slot leaves hover and moving state under the old window's key.** Cause: cleanup uses the latest
   callbacks. Effect: stale `system:A` contact; `magnifierMoving` stuck true after a drag interrupted by a
   slot change. Sites: `WorkspaceShellPanels.kt` 156, 179, 200; `WindowMagnifierPanel.kt` 138-149.
3. **Zero-sized popup reaches `MonitorMesh`.** Cause: no size validation between decode and placement.
4. **`producerGeneration` is dead** (owner: remove).
5. **Redundant `owner != null`** in `WindowToolbarState.kt:199` (owner: remove).

### Confirmed by the owner as report-only
- Companion depth scale forced to 1: `WindowMagnifierPanel.kt` 801 and 1410. A reused child canvas may sit
  at the wrong depth. Needs a headset.
- Shell slots by list position: `WorkspaceShellPanels.kt` 47-58. Proposed fix: keep slot assignment with
  `retainedChildSlots` (`NativePaneReuse.kt`), as companion panes do, so a window keeps its native slot
  when siblings appear or disappear.

### Suspected, not verified (report with file and line)
- **Shell panel child popups may never appear.** `WorkspaceCompanionPanes.kt:44` keys shell owners as
  `"system:${it.id}"`, and line 53 looks the owner up in `submissions` under that key. Shell panels publish
  under `"shell:${live.id}"` (`WorkspaceShellPanels.kt:204`). `submittedOwner` would then be null, `popups`
  empty (lines 60-63), and no companion would be composed for a shell panel. `CompanionPanePlacement.kt:61`
  also treats `system:` owners specially. Check the git history of both key choices before concluding; a
  headset observation would settle it.
- **Flat pane scale may alternate between frames.** In the loop, for a flat pane with no native sphere:
  `layerScale = presented.width / target.width`, `localPresented = retainedPaneCanvasFrame(presented,
  previousPresentationScale)` so local width = P/s, `sizeScale = localWidth / target.width = P/(s·T)`,
  `desiredEntityScale = layerScale * sizeScale = P²/(s·T²)`, and `next.width = localWidth * appliedScale`.
  Worked example: T=1, P=0.9, s=1 gives desired 0.81 and next width 0.9; the following frame with s=0.81
  gives desired 1.0. Not reproduced; the JVM cannot run the panel. Relevant because the popup fix makes
  flat popups take this branch again. Sites: `WindowMagnifierPanel.kt` 1408-1478.
- The mirror path never sets `resources.hasFrame` and never resets `failureToken`/`retryPolicy`
  (`WindowMagnifierPanel.kt` 1086-1094). Conservative rather than wrong.
- `retryPolicy` and `failureToken` are remembered per `resources`, so they survive a window change in a
  slot (`WindowMagnifierPanel.kt` 128-137).
- `resources.freePlaced` survives a window change in a slot (`MagnifierResources.clearInteraction`).
- The input listener captures `topologyKey` for log lines while the effect keys do not include it; child
  slots change `topologyKey` together with `regionId`, so this is log-only.
- `MagnifierRayDrag.move` has an unused `window` binding.

### Reviewed and judged safe
- First-frame and error callbacks after retirement: both check `resources.generation == generation`, and
  the first-frame path also checks pool membership and `!entity.isDisposed`.
- `topologyKey` is not an effect key, but it changes together with `window.id`, `regionId` or `captureId`.

## 5. Proposed solutions (intended, none applied)

### Fix 1: foreground fit (one commit, with a JVM test)
Add a pure function, for example in `WindowMagnification.kt` (or the later split file for foreground
rules):

```kotlin
internal fun keepsAuthoredPaneDepth(
    fixed: Boolean,
    companionOwnerId: Long?,
    foregroundOwnerKey: String?,
    foregroundBelowKeys: Set<String>,
): Boolean = (fixed || companionOwnerId != null) &&
    foregroundOwnerKey == null && foregroundBelowKeys.isEmpty()
```

In the effect, after `projectionEye` (line 209), compute once:
`val authoredDepth = keepsAuthoredPaneDepth(initial.fixed, companionOwnerId, foregroundOwnerKey,
foregroundBelowNow.value)`. Then replace `frame.fixed` (218) and `companionOwnerId != null || frame.fixed`
(238) with `authoredDepth`, `requested.fixed` (801) with `authoredDepth`, and `target.fixed` (1410, 1461)
with `authoredDepth`.

Why this keeps authored objects and companions unchanged: every production pane is `fixed`; authored
panes and companions pass no foreground keys, so `authoredDepth` is true exactly where `fixed` was true
for them. Popups and the drag preview pass foreground keys, so they take the pre-`c0358d8` branches. The
non-fixed branches stay as they are. `foregroundBelowNow` is read once per effect run; the popup's key set
does not change without a composition that restarts or recomposes the panel (verify this when editing).
The native statement order does not change; only branch conditions change.

Test in `focus_interaction.py`, a new `internal fun checkAuthoredPaneDepth()` called from `main`:
authored fixed pane keeps depth; companion keeps depth; a fixed pane with `foregroundBelowKeys` does not;
a fixed pane with `foregroundOwnerKey` does not. Also assert that a shell-popup-like fixed pane passed
through `foregroundMagnifierPopup` ends in front of its owner (the existing check at lines 609-629 already
covers the geometry; the new part is the decision).

Decide and report the drag preview: it is transient UI with `foregroundOwnerKey = "reference"`, so the
rule above includes it. Mention that in the report.

### Fix 2: shell slot cleanup (one commit, with a JVM test)
- Add to `MagnifierContacts` a method that clears one owner on both hands, for example
  `fun release(owner: String)` that calls `update(owner, side, null, null)` for `LEFT` and `RIGHT`
  (`update` already ignores a clear from a non-owner).
- In `WorkspaceShellPanels`, extend `DisposableEffect(live.id)` to capture `val id = live.id` and on
  dispose call `magnifierHands.release("system:$id")` and `onMoving(id, false)` in addition to
  `systemRuntime.remove(id)`. `onMoving(id, false)` removes `system:id` from `fixedEditing` and records
  the placement, the same as a normal gesture end.
- Consider using `release` in `WorkspaceCompanionPanes:123-131` too (same behavior).
- Test: `MagnifierContacts` release clears only that owner's entries and leaves a newer owner's entry.

### Fix 3: zero-sized popups (one commit, with a JVM test)
Filter `width <= 0 || height <= 0` in `childPaneOrder` (companion path). Shell popups come from
`systemInfo.systemWindows`, not from `childPaneOrder`; add the same guard where `WorkspaceShellPanels`
builds `shellRows` (line 47-51), or wherever the shell popup pane is built, so both popup sources are
covered. Extend `checkCoincidentChildren` in `focus_interaction.py` with zero and negative sizes.

### Removals (one commit)
- Remove `producerGeneration` from `SubmittedPane`; drop the argument in `WindowMagnifierPanel:922` and in
  the seven check constructions listed in section 3. Keep the `producer_generation=` log text.
- `WindowToolbarState.kt:199`: `if (mesh != null)`.

### Pane keys (one commit)
New `pane/PaneKeys.kt` with builders and tests for `menu:`, `popup:`, `system:`, `shell:`, `detached:`,
`reference`, `window:` and the `system:`→`shell:` conversion, key text identical. Use it from files in the
area (`MagnifierContacts`, `WorkspaceCompanionPanes`, `WorkspaceShellPanels`, `WindowMagnifierPanel`,
`ToolbarHover`, `WorkspaceLayoutCommands`, `CompanionPanePlacement`). Leave `WorkspaceRuntime.kt` and
other out-of-area users alone. Add the file to every check that compiles a file using it.

### Splits (after the fixes, separate commits)
Candidate split of `WindowMagnification.kt`: gaze state machine (`WindowMagnification`); `MagnifiedWindow`,
`PaneLayoutFootprint`, `magnifiedWindow`; projection and frame geometry (`magnifierGeometry`,
`magnifierFrame`, `projectPaneAtPlacement`, `fixedMagnifierGeometry`, `projectMagnifier`, `basisRotation`,
`facingMagnifierRotation`, `framedMagnifierGeometry`); foreground and desktop clearance
(`centerPaneSphere`, `aimRetainedPaneSphere`, `paneFrontRadius`, `desktopPaneLimit`,
`retainedDesktopClearanceScale`, `placePaneInsideDesktop`, `foregroundMagnifierPopup`,
`retainedPaneDepthScale`, `desktopForegroundCutouts`, `keepsAuthoredPaneDepth`); hit and content mapping;
saved placement (`resizedMagnifier`, `saveFixedMagnifier`, `fixedMagnifier`); companions
(`childPaneOrder`, `stickyMagnifier`); drag (`oneHandLayerPosition`, `angularMagnifierPlacement`,
`lateralHandDelta`, `MagnifierRayDrag`).

`WindowMagnifierPanel.kt`: break the effect into named steps held by small classes, moving whole blocks so
native statement order, journal lines, awaits and frame boundaries stay identical. If the surface creation
moves to another file, extend `check-native-wiring.py` to that file.

Then `PaneCornerResize.kt` (keep `video.transformPoseTo(pose, parent)` text in that file),
`LayoutAdjustment.kt`, `PalmMenu.kt`, `WindowActionsMenu.kt`, `CursorTopology.kt`, `WindowToolbarState.kt`.
Tidy smaller files: file comments, KDoc, names with units, constants, explicit imports, consistent
parameter names across the five pane composables.

## 6. Changes implemented

None. The working copy is identical to `base`.

## 7. Partially implemented or unverified changes

The seven edits for fix 1 were submitted and all were rejected or aborted; none landed (verified with
`git status` and a grep for `keepsAuthoredPaneDepth`). Their text is reproduced in section 5.

## 8. Tests performed

- Turn 1: `python3 scripts/check-native-wiring.py` passed on the untouched copy.
- Baseline (turn 2): `fmt.sh pane` 0 changes; `build.sh pane :app:compileDebugKotlin --rerun-tasks`
  BUILD SUCCESSFUL (warnings only, including `WindowToolbarState.kt:199 Condition is always 'true'`);
  `check.sh pane`: 30 passed, 0 failed.
- Nothing has been run since, because nothing changed.

## 9. Outstanding work, in priority order

1. Re-confirm the copy is clean (`git status`, `git log`), then apply fix 1 with its test; run
   `fmt.sh pane`, `build.sh pane`, `check.sh pane focus_interaction`; commit.
2. Fix 2 with its test; same checks; commit.
3. Fix 3 with its test; same checks; commit.
4. Removals (`producerGeneration`, toolbar null check); update the check constructions; run
   `focus_interaction` and `magnifier_transition`; commit.
5. `PaneKeys.kt`; update check file lists; commit.
6. Split `WindowMagnification.kt`; update every check's `production(...)` list; run all checks; commit.
7. Split `WindowMagnifierPanel.kt` with identical native order; extend `check-native-wiring.py` if needed;
   run `native_surface_lifecycle`, `magnifier_transition`, `curved_resize` and the wiring script; commit.
8. Split and document the other large files; tidy the small ones; expand wildcard imports.
9. Final: `fmt.sh` leaves no changes, build passes, all 30 checks pass, wiring script passes, read the full
   `git diff base` for accidental behavior changes, leave no stray files, write the ≤700-word report.
10. Verify the suspected shell-owner key mismatch (section 4) by reading git history; report it.

## 10. Approaches considered and dropped

- Stopping in turn 1 because `BRIEF.md` was missing. The owner restored it and told the session to proceed.
- Treating the `frame.fixed` branch as uncommitted work. Wrong: it is in `c0358d8`; the first pickaxe
  search missed it because of spacing. Search with `-S'frame.fixed->frame'`.
- Removing the non-fixed branches from the panel because every production pane is `fixed`. Dropped: the
  checks and other callers may rely on them, and the brief forbids behavior change beyond confirmed fixes.
- Removing `retainedDesktopClearanceScale` as unused. Wrong: the panel and `focus_interaction.py` use it.
- Fixing the flat-scale alternation as part of the popup fix. Dropped: not reproduced, and the owner asked
  for confirmed fixes only. Report it.
- Guarding popup sizes in `net/WindowCapturePool.kt`. Dropped: another agent owns that file.

## 11. Point of interruption

The baseline and all reading were finished. The session had just submitted the first edits for fix 1
(the `keepsAuthoredPaneDepth` function and five condition replacements in `WindowMagnifierPanel.kt`).
All seven were rejected or aborted, and the copy is unchanged.
