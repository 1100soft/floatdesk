# Refactoring progress

Active queue and completion rules are in [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md).

## Starting state

Rechecked 28 December 2026. Main checkout HEAD `f61b71a` has 234 entries in
`git status --porcelain` (including untracked paths grouped by directory). The prior formatting,
package moves, documentation rewrite and launcher changes are uncommitted. All six old isolated
repositories under `~/.cache/fdwork/` are still at `1a8adcd` (base). Their status matches the
interrupted state in the handoff.

| Old copy | Current evidence | First intended review |
| --- | --- | --- |
| runtime | Three modified files, two untracked; new store check previously failed compilation | M01 |
| pane | Clean | M06 |
| netmedia | Staged rename with modifications, other modified and untracked decoder files | M12 |
| session | Modified/deleted tracked files and untracked split modules | M20 |
| platform | One modified file, three unwired source files and stray handoff directory | M23 |
| desktop | Two modified geometry files; previously reported uncompilable | M28 |

No phase 3 changes have been integrated by this planning turn. On 28 December the current main
checkout passed the default verification suite (36/36, including all 30 JVM checks).

- `python3 scripts/verify.py` — 36/36 passed, exit 0. Logs: `/tmp/floatdesk-verify-oddcfxsu`.
- `python3 scripts/verify.py --group python` — 3/3 passed, exit 0. Logs: `/tmp/floatdesk-verify-7jw3j32l`.
- Documentation links, module numbering and whitespace checked.
- Android build/lint, isolated release/integration, Java smoke compilation and headset observations
  remain pending. M00 can reuse the default results if its source snapshot matches this checkout.

## Queue state

| Modules | Status | Next action |
| --- | --- | --- |
| M00 | Integrated and verified | Baseline recorded; start M01 |
| M01 | Integrated and verified | Workspace persistence complete; start M02 |
| M02 | Integrated and verified | Live palm editor state fixed; start M03 |
| M03 | Integrated and verified | Gesture-loop failure and release paths complete; start M04 |
| M04 | Integrated and verified | Workspace and input helpers complete; start M05 |
| M05 | Integrated and verified | Runtime split complete; start M06 |
| M06 | Integrated and verified | Commit `6eb1a23` |
| M07 | Integrated and verified | Commit `a87e0fc` |
| M08 | Integrated and verified | Commit `950b241` |
| M09 | Integrated and verified | Commit `498d137` |
| M10 | Integrated and verified | Commit `d12ca50` |
| M11 | Integrated and verified | Commit `546f3dd` |
| M12 | Integrated and verified | Commit `2710115` |
| M13 | Integrated and verified | Commit `5c8dcfb` |
| M14 | Integrated and verified | Commit `0378f01` |
| M15 | Integrated and verified | Commit `9fb823d` |
| M16 | Integrated and verified | Commit `61cefdc` |
| M17 | Integrated and verified | Commit `1371cc6` |
| M18 | Integrated and verified | Commit `e45eea0` |
| M19 | Integrated and verified | Commit `7aadbbd` |
| M20 | Integrated and verified | Commit `53daa70` |
| M21 | Integrated and verified | Commit `a61e115` |
| M22 | Integrated and verified | Commit `f48ec29` |
| M23 | Integrated and verified | Commit `ff8094f` |
| M24 | Integrated and verified | Commit `578df13` |
| M25 | Integrated and verified | Commit `18c93bf` |
| M26 | Integrated and verified | Commit `07df56b` |
| M27 | Integrated and verified | Commit `8531272` |
| M28 | Integrated and verified | Commit `f4aa9ac` |
| M29 | Integrated and verified | Commit `fe191ca` |
| M30 | Integrated and verified | Commit `0054c9b` |
| M31 | Integrated and verified | Commits `08926da`, `bf76816`; [final report](FINAL_REPORT.md) |

Working agreement since M05 (user, 28 December 2026): one local commit for each finished module on
`correction/wip-merge-reviewed-72ace75`, no push, `.handoff/` and `.agent-artifacts/` left out.
The baseline commit `1fd20eb` holds everything up to and including M04. Evidence lives in
`~/.cache/floatdesk-refactor/`, because `/tmp` is cleared: a copy of every `/tmp/floatdesk-m0*`
directory and, under `logs/`, of every check log named below. Helper scripts there:
`newcopy.sh mNN` (isolated copy), `shards.sh N` (all JVM checks in N parallel parts, run from a tree
root), `integrate.sh mNN` (save the reviewed diff, refuse changed destinations, copy).

## Module records

Add a record before editing a module and update it after each coherent substep. If the session terminates early, record the last coherent
step and exact next command or edit before yielding when possible. A later agent continues from
that record and checks actual working-tree state. Keep previous results when a retry is needed.

Use the following fields for each module.

- Module, status (pending / ready / in progress / blocked / verified / integrated), date
- Starting snapshot and working directory
- Prior copy/report evidence consulted
- Completed changes, remaining steps and edited paths or patch location
- Checks executed, exit outcomes and log paths
- Diff review and integration status
- Documentation updates, compatibility decisions and remaining headset checks
- Exact next action or blocker

## M00 — integrated and verified (28 December 2026)

Starting revision `f61b71a`; isolated source snapshot `/tmp/floatdesk-m00-20261228/source`,
with SHA-256 manifest and full main/copy status plus staged and base diff statistics in its parent.
Snapshot includes uncommitted and untracked source and excludes Git metadata, build outputs, caches,
and `.agent-artifacts`. Six original copies remain untouched at `1a8adcd`. Consulted handoff
sections 4 and 7, current guidance, and the module gate. No product changes are planned.
Baseline default, Android and isolated host integration checks are running; device observations
remain pending. Next: compile Java smokes against snapshot debug classes, run private manual checks,
record results and verification inventory.

M00 checkpoint: isolated integration `python3 scripts/verify.py --group integration` passed
7/7, logs `/tmp/floatdesk-verify-0mwjsxh5`. Manual private-X11 `check-mouse-x11.py` and
`check-static-stream.py` passed; logs and full check/test inventories are in
`/tmp/floatdesk-m00-20261228/`. Java smoke compilation against the snapshot debug classes failed
with the four previously documented errors, log `smoke-javac.log` and reproduction script alongside it.
No device smoke was run. Android (`/tmp/floatdesk-verify-fsbo7u3x`) and default verification
(`/tmp/floatdesk-verify-cjxhacml`) are still running; debug APK assembled. Exact next step: collect
both results, review source comparison and record final baseline and restart point.

M00 Android checkpoint: first `python3 scripts/verify.py --group android` timed out at the
300-second per-check limit during lint after `assembleDebug` (`/tmp/floatdesk-verify-fsbo7u3x`,
1/2); retry with `GRADLE_USER_HOME=$HOME/.gradle` passed 2/2
(`/tmp/floatdesk-verify-byiho10g`). Built `DeskConnection` has three-argument `onHello` while
`ControlRecoverySmoke` reflects two; evidence `onhello-signature.txt`, repair assigned M16.
Clean source-only snapshot and relative SHA-256 manifest are `pristine/` and
`pristine-sha256.txt` under `/tmp/floatdesk-m00-20261228`; its progress ledger reflects this
in-progress work. Source comparison excluding generated files and progress found no content changes.
Default verification is still running; next collect its final result and complete the ledger.

M00 completion: `python3 scripts/verify.py` passed 36/36 in the isolated source copy,
logs `/tmp/floatdesk-verify-cjxhacml`. Android retry passed 2/2 and integration passed 7/7
as above. `python3 scripts/check-mouse-x11.py` and `python3 scripts/check-static-stream.py`
passed on private Xvfb, using the isolated release; their logs are in the M00 artifact directory.
The manual scripts are not selected by `verify.py`; `verification-inventory.txt` records all
selected commands and the separate device-only compositor check, and `rust-test-inventory.txt`
records test names. Java smoke javac failed with the four known baseline errors in
`InPlaceWindowSmoke.java:36`, `VideoCompositorSmoke.java:87`, and `WindowFanoutSmoke.java:28,44`;
`ControlRecoverySmoke.java:52` additionally has the verified reflection arity mismatch. No
smokes were executed on a device. M16 owns those repairs; no checks were weakened.

Integration consists only of this progress ledger; no product source, requirements, architecture,
open issues, or compatibility behavior changed. Main-tree status and the six copies' complete
status, staged and base-diff summaries are retained in `/tmp/floatdesk-m00-20261228/`. The
source snapshot was compared to the main tree excluding generated files and this ledger; only
directory timestamps differed. Preserve the snapshot and all logs. No headset observation was
made: composition, depth, hit areas, input, native lifetime, thermal behavior and wake remain
headset-only observations in ordinary use, per open issues.

Exact restart: start M01 in a fresh isolated copy of the latest integrated main tree; read the
runtime report sections named by the plan and review the runtime copy's persistence patch and
failed `workspace_store.py` check before editing. Follow the M01 gate and update this ledger.

## M01 — integrated and verified (28 December 2026)

Starting revision `f61b71a`, isolated current-tree source snapshot `/tmp/floatdesk-m01/source`;
original workspace files and harness retained alongside it, old runtime diff in
`/tmp/floatdesk-m01/old-copy.diff`. Reviewed runtime report, handoff §8.5, current source and
the old copy's tracked and untracked persistence patch. Old copy remains untouched.
Initial port with real Android SDK JSON sources passed `workspace_store` (logs
`/tmp/floatdesk-verify-vyto_sgy`). Further recovery and retry changes underway in the isolated
copy, targeted verification started in `/tmp/floatdesk-verify-2gy1mt5z`.
Next: collect targeted results, complete failure tests, review full diff, integrate selected
paths and run full default and Android verification. No main product changes yet.

M01 integration checkpoint: targeted geometry, monitor management, arrangement and workspace
regression checks passed (4/5 initial run, `/tmp/floatdesk-verify-2gy1mt5z`). The store check
initially failed to compile because the harness strips org.json imports; explicitly imported
JSONException in the check (failed retry `/tmp/floatdesk-verify-3uf5q2zc`). The corrected store
check passed `/tmp/floatdesk-verify-8flz50ty`, and the extended direct-save/legacy-key tests passed
`/tmp/floatdesk-verify-hqs1htkn`. Ruff lint and format and ktfmt passed on changed sources.

Reviewed `/tmp/floatdesk-m01/workspace-reviewed.diff` and harness/docs/test changes. Integrated
only four workspace sources (WorkspaceStore, WorkspaceJson, LayoutRecordJson, new
WorkspaceMigration), new workspace_store check, harness classpath support, checks README,
architecture and open issues. Compared each original destination against its starting snapshot
or M00 pristine files and checked new paths absent. No overlaps. The new check compiles installed
Android SDK org.json sources with platform annotation metadata removed, using javac. No runtime
dependencies changed.

Resolved hypotheses: history/slot invalid files retain immediate archive move; workspace copies
before overwrite including direct save; missing records preserve original decoded first-screen
origin migration; I/O and JSON catches are narrow; history failure still saves workspace, and
failed workspace writes do not advance history; comparison failure means placement may have
changed; slot reads isolate errors; missing history index is -1; check imports actual JSON and
stubs Log with throwable overload (workspace_regressions retains its independent stub); JSON
null/invalid numbers default; all-null monitor layout remains empty with peer settings intact.
Regression tests cover these, legacy round trips, history selection, archives, failed-write retries,
slot peers, focus/resize repair and session-only viewer state.

Next: collect integrated default and Android verification; record results and completion gate,
or fix any change-induced failure. No headset installation or observation.

M01 Android checkpoint: `GRADLE_USER_HOME=$HOME/.gradle python3 scripts/verify.py --group android`
passed 2/2 on the integrated tree (Kotlin formatting, debug APK assembly and lint), exit 0,
logs `/tmp/floatdesk-verify-_krko88g`. Integrated default verification continues in
`/tmp/floatdesk-verify-9ssorl7o`; Rust, Python/native wiring and the first JVM checks have passed.
Next: collect the final default result and close M01 if green.

M01 completion: `python3 scripts/verify.py` passed 37/37 on the integrated main tree, exit 0,
including all 31 JVM checks and the new real-Android-JSON store regression. Logs
`/tmp/floatdesk-verify-9ssorl7o`. Android verification passed 2/2 as recorded above. The module
diff and path comparison were reviewed before integration; final source comparison with the
isolated reviewed copy matched. No remaining change-induced check failures.

Workspace persistence is now split into JSON decoding, pure migration and repair, and locked
file/history/slot operations. Architecture and checks README describe the recovery and test
prerequisite. Open issues links the module evidence. Existing requirements already require
corrupt transforms to be repaired while valid settings and placements survive, so the product
contract needed no edit. No native, gesture, host, protocol or tracking changes were needed.
The prior M00 Java smoke compile defects remain assigned to M16.

Headset observation: none. Saved-layout restore and seating during ordinary headset use remain
device observations; the JVM checks verified placement geometry and persistence, and the Android
debug APK built and linted successfully. The live host service and release binary were untouched.

Exact restart: begin M02 in a fresh isolated copy of the latest integrated main tree and follow
the palm editor state module instructions. Preserve M01, the six original copies and the logs
above.

## M02 — integrated and verified (28 December 2026)

Starting revision `f61b71a` with integrated M01 and uncommitted package moves.
Working snapshot `/tmp/floatdesk-m02/source` excludes Git metadata, build outputs and caches.
Consulted runtime report sections 3–5 and 12–13, handoff sections 5 and 8.5, requirements,
architecture and open issues. The old runtime copy did not implement M02. Next: replace
composition-time editor capture with a live read, add input transition regression, run
targeted checks, review and integrate.

M02 checkpoint: the isolated patch replaces the captured boolean with a local accessor
reading the delegated Compose editor state on every use (visibility, gaze, input gate,
action eligibility, and render arguments). Effect keys and input timing are unchanged.
The focus check compiles the actual accessor with a mutable-state substitute, exercises
enter/exit and repeat transitions with one retained tick callback, including a missing
live panel, and guards the runtime call sites. It and gestures passed in
`/tmp/floatdesk-verify-q7sk35jr`; the previous turn was interrupted during mouse_gestures.
Retry of mouse_gestures and panel_input is running in `/tmp/floatdesk-verify-3gdsgaxy`.
Reviewed four-path diff in `/tmp/floatdesk-m02/reviewed.diff`; baseline path hashes match.
Next: collect retry, integrate the reviewed paths, then run integrated default and Android checks.

M02 integration checkpoint: mouse_gestures and panel_input retry passed 2/2,
`/tmp/floatdesk-verify-3gdsgaxy`, so all four targeted checks passed. Ruff lint/format
and ktfmt ran successfully in the isolated snapshot. Rechecked the four baseline hashes
and applied the reviewed diff; all four integrated paths match the isolated reviewed
files byte-for-byte. Updated the checks README and open issues with the regression
coverage and unresolved pause/missing-root focus gap. No requirements change or native
change. Next: run and collect integrated default and Android checks.

Integrated verification started: default `python3 scripts/verify.py`, logs
`/tmp/floatdesk-verify-48ynemwm`; Android
`GRADLE_USER_HOME=$HOME/.gradle python3 scripts/verify.py --group android`, logs
`/tmp/floatdesk-verify-ld58mwdy`. Exact next step: collect both exit results and
record completion if green. No live service or headset action.

M02 compiled-state evidence: Android debug assembly succeeded. `javap -p -c` on
`WorkspaceRuntimeKt$FloatdeskApp$22$1` confirms all three loop uses load the captured
`MutableState<PalmEditSession>` delegate and invoke the accessor, at bytecode offsets
4714, 5456 and 9331. The accessor dereferences the live state. Full disassemblies are
`/tmp/floatdesk-m02/gesture-loop-bytecode.txt` and `runtime-bytecode.txt`.
Android lint and the full default suite continue.

M02 Android checkpoint: integrated Android verification passed 2/2 (Kotlin formatting,
debug APK assembly and lint), exit 0, logs `/tmp/floatdesk-verify-ld58mwdy`.
Default verification is still running. Rust, Python/native wiring and the integrated
focus regression have passed so far. Next: collect the remaining default results.


M02 completion: integrated default verification passed 37/37, exit 0, logs
`/tmp/floatdesk-verify-48ynemwm`. Android passed 2/2 as above. The actual coroutine's
compiled delegate reads confirm the state is live without restarting the session effect.
Targeted regression cases exercise input blocking with a visible or missing palm panel,
and input resumption after editing ends, including repeated transitions. The existing
focus gate still blocks focus taps while the live palm panel is present.

Remaining headset observation: ordinary Edit/Save/Cancel transitions, palm turning away,
draft preservation through resume, and resulting input behavior. The pause and missing-root
branches still clear the live panel (`WorkspaceRuntime.kt:904,966`), so focus can be
accepted before the live panel returns (`input/WorkspaceInputGate.kt:26`). The edit session
and draft remain, with Hand Mouse and window drag gated by live editor state. This known
gap is recorded in open issues. No headset action or observation, service restart,
release binary replacement or commit. No product requirement changed.

Exact restart: begin M03 in a fresh isolated copy of the latest integrated main tree.
Follow the gesture-loop failure and release-path instructions in the plan.

## Independent review of M00–M02 (28 December 2026)

Reviewed the completion records and retained verification artifacts for M00 and M01, and the full
M02 patch, integrated source, regression test, and compiled coroutine/accessor evidence. Compared
all application, host, checks, scripts and documentation paths against the M00 pristine snapshot.
Only the declared M01/M02 source, test and documentation paths differ. The current M01 workspace
sources and harness/check match its reviewed isolated copy; all four M02 paths match its reviewed
copy byte-for-byte. M00 baseline artifacts include the expected Java smoke failures assigned to M16.

M02's accessor reads the remembered Compose state; the three loop call sites all invoke it with the
live state delegate. The retained callback regression covers entering/leaving edit, repeated edits
and missing-panel gating. The unresolved focus-tap gap during missing-panel recovery is accurately
recorded in open issues and remains outside M02's approved change. No blocking finding in M02.
M01's persistence regression covers the specified damaged workspace/history, archive, retry and
legacy round-trip cases; the new test requires SDK sources as documented in the checks README.

Independent verification from the current integrated tree: `python3 scripts/verify.py --group jvm
--only jvm-focus_interaction --only jvm-gestures --only jvm-mouse_gestures --only jvm-panel_input
--only jvm-workspace_store` passed 5/5, exit 0. Logs `/tmp/floatdesk-verify-rovizflw`. Existing full
suite and Android results are retained from the implementation agents; no device observation was
made. M03 is ready.

## M03 — integrated and verified (28 December 2026)

Starting revision `f61b71a` with integrated M01/M02, isolated current-tree source
`/tmp/floatdesk-m03/source`. Reviewed runtime report tick order, owner decisions,
handoff and current docs. Old runtime copy has no M03 implementation.
M01 already catches I/O and JSON errors at the store operation boundary.
Next: implement conversion-only failure handling and shared skipped-frame input release,
then verify and review before integration.

M03 isolated implementation checkpoint: conversion exceptions are tagged only at
SceneCore coordinate operations and recovered at the five sampling steps (root scale/head,
eye rays, viewer midpoint, hand joints/palm, mouse wrist). Cancellation and unrelated
exceptions propagate. Missing root and invalid scale also call shared skip cleanup, which
drains captured pinches, cancels focus/window/mouse ownership and releases pointer/scroll.
Pause and normal unmappable release use the same pointer dispatch path. The dispatch retains
the last valid queued drag point and epoch, preserving edge ordering without a protocol change.
Existing M01 store I/O/JSON catches and atomic write tests cover loop saves/recordLayout.

Initial focus regression, gestures, hand_quality and hand_snapshot passed in
`/tmp/floatdesk-verify-0_u3z1_f`; remaining targeted checks are running. Extended focus/UDP
release checks started in `/tmp/floatdesk-verify-stkyrjea`. Isolated Android debug assembly
passed initially; formatting check exposed a second-pass ktfmt wrap in WorkspaceRuntime,
corrected by rerunning formatter. Android lint still running (initial log
`/tmp/floatdesk-verify-866q13n6`). The final reviewed patch and baseline hashes will be
regenerated after targeted results. No integrated application changes yet.

Next: collect both targeted runs, verify final format and diff, integrate only reviewed paths,
then run default and Android verification on the integrated tree.

M03 integration checkpoint: targeted suite passed 8/8, exit 0, including the existing
failed-write/retry store test (`/tmp/floatdesk-verify-0_u3z1_f`). Extended failure regressions
passed 2/2, exit 0 (`/tmp/floatdesk-verify-stkyrjea`), including scroll end, cancellation
identity, unrelated error propagation, rearming, release edge with null host point, cached
valid coordinates, removed monitor and stale connection epoch over loopback UDP. Isolated
Android assembly/lint passed; initial combined check was 1/2 due to ktfmt on the runtime,
corrected and subsequent isolated `format-kotlin.py --check` exited 0. Ruff lint/format passed.

Reviewed the complete final diff `/tmp/floatdesk-m03/reviewed.diff`, including the new
conversion helper. All 13 destination paths were compared with the M02 snapshot and checked
against `baseline-hashes.txt` immediately before integration. Integrated all 13 paths with
byte-for-byte post-copy comparison. Architecture and checks README now describe recovery;
open issues lists ordinary-use headset confirmation. Existing requirements already require
release on tracking loss and pause. No gesture thresholds, native calls, saved keys or wire
fields changed. If the drag's monitor disappeared, use monitor 0 when available; if the
catalogue is empty, attempt the last known index. UDP delivery and host expiry when the
connection is unavailable remain subject to the existing host behavior.

Next: run integrated default and Android verification and record results.

Integrated verification started: default `python3 scripts/verify.py`,
logs `/tmp/floatdesk-verify-p5egjspe`; Android
`GRADLE_USER_HOME=$HOME/.gradle python3 scripts/verify.py --group android`,
logs `/tmp/floatdesk-verify-nij7yo46`. Rust format/tests/clippy and Python
lint/format/native wiring passed. Exact next step: collect final integrated results and
mark M03 complete if both are green. No headset installation or service action.

M03 Android checkpoint: integrated Android verification passed 2/2 (Kotlin format,
debug assembly and lint), exit 0, logs `/tmp/floatdesk-verify-nij7yo46`. Default
verification continues in `/tmp/floatdesk-verify-p5egjspe`; Rust/Python and the first
JVM checks passed. Next: collect the default result and complete the ledger.


M03 completion: integrated `python3 scripts/verify.py` passed 37/37, exit 0,
logs `/tmp/floatdesk-verify-p5egjspe`. Integrated Android format/debug build/lint passed
2/2, exit 0, logs `/tmp/floatdesk-verify-nij7yo46`. All 13 application, check and
documentation paths still match the reviewed isolated copy. No remaining change-induced
failures. M01's failed writes and retries are exercised again by workspace_store. The
new tests cover conversion failure, later valid input, cancellation and unrelated exception
propagation, drag/scroll cleanup, invalid and absent release points, repeated release and
epoch scoping. The successful normal frame order and effect keys are preserved.

Headset observations: none. Ordinary-use confirmation of release and recovery after a
missing root or SDK coordinate failure remains in open issues. M02's missing-panel focus
gap and M00's device smoke compile defects remain as recorded. No forced tracking loss,
headset install, live service restart, release binary replacement or commit.

Exact restart: begin M04 in a fresh isolated copy of the latest integrated main tree.
Follow the workspace and input helper extraction sequence and run each targeted check.
Preserve completed M01–M03 and the six old copies.

## Independent review of M03 (28 December 2026)

Reviewed the complete M03 patch and current implementations of the gesture loop, coordinate
recovery, gesture dispatch and pointer dispatch, including the host's pointer validation.
Compared the integrated application, test and documentation paths against the M02 source and
M03 reviewed copy. All 13 declared paths match the M03 copy byte-for-byte; no unrelated source
changes were found. Every identified gesture-loop SDK coordinate sampling site uses the scoped
recovery boundary; cancellation and unrelated errors propagate. Missing root, invalid scale,
conversion failure and pause route through held-input release. The host accepts the cached
normalized coordinates and validates the monitor and sequence; stale-epoch fallback is discarded.
Preserve the new last-drag-point lifetime and release tests when implementing M14 and M17.

Independent verification on the integrated tree: `python3 scripts/verify.py --group jvm
--only jvm-focus_interaction --only jvm-pointer_dispatch --only jvm-gestures
--only jvm-mouse_gestures --only jvm-hand_snapshot --only jvm-hand_quality
--only jvm-workspace_regressions --only jvm-workspace_store` passed 8/8, exit 0, logs
`/tmp/floatdesk-verify-_siwn4ph`. The agent's full default (37/37) and Android (2/2) results
remain valid evidence for these unchanged paths. Ordinary-use headset verification and existing
connection-loss delivery limits remain recorded in open issues. No blocking finding. M04 is ready.

## M04 — integrated and verified (28 December 2026)

Starting revision `f61b71a`, integrated M01–M03. Isolated current-tree snapshot
`/tmp/floatdesk-m04/source` excludes generated builds, caches and private artifacts.
Reviewed the runtime report and old runtime copy status/diff against `1a8adcd` (only M01
store changes there). No old code imported.

Workspace placement extracted into `ViewLayers.kt`, `OriginTransforms.kt` and the
remaining desktop framing in `WorkspacePlacement.kt`. Targeted checks in
`/tmp/floatdesk-verify-r33obb78`; focus check passed. Window snapping, grab state and
drag ray extracted into `WindowInteraction.kt`, `WindowGrabController.kt` and
`WindowDragRay.kt`. Mouse update split into contact sampling, blocked cancellation,
held update, movement, scroll, release and acquisition; `PinchFrameBuffer.kt` separates
the synchronized sample buffer. Input targeted checks in `/tmp/floatdesk-verify-kp57hgjo`;
focus check passed. Settings page functions and diagnostics canvas/glyph rendering extracted;
diagnostics geometry passed in `/tmp/floatdesk-verify-jc8s4x0m`. Isolated Android build/lint
running in `/tmp/floatdesk-verify-bosdba2f`. Ruff lint/format and native wiring passed.
Architecture and checks README updated in copy. No behavior changes intended.

Next: collect targeted results and Android build/lint, review complete diff, confirm
starting files match integrated M03 and integrate only reviewed paths. Run integrated
default and Android verification and record results. No headset or service actions.

M04 integration checkpoint: targeted workspace/focus/screen checks passed 4/4
(`/tmp/floatdesk-verify-r33obb78`); input checks passed 4/4
(`/tmp/floatdesk-verify-kp57hgjo`); screen arrangement/diagnostics geometry passed 2/2
(`/tmp/floatdesk-verify-jc8s4x0m`). Isolated Android debug assembly succeeded; lint pending.
Reviewed all source moves against the M03 originals by comparing declaration bodies, plus
the mouse step extraction and settings call sites. All settings page bodies match; the
fixed focus toggle and page effect keys stay in the navigation shell. No gesture thresholds,
native operations, saved keys or protocol behavior changed. `javap -public` signatures for
DiagnosticsCanvas, HudGlyphTexture, DiagnosticsGeometryKt, Pose and WorkspaceStore match M03.
Reviewed complete patch: `/tmp/floatdesk-m04/reviewed.diff`. All 25 destination paths
matched the M03 source or were new, checked again against `baseline-hashes.txt` immediately
before copying. All 25 integrated paths match the isolated source byte-for-byte.
Architecture and checks README updated; requirements and open issues remain applicable.

Next: collect isolated Android lint result, run integrated default and Android verification,
and record final results.

Integrated verification running: default `python3 scripts/verify.py` in
`/tmp/floatdesk-verify-i3jis01e`; Android `GRADLE_USER_HOME=$HOME/.gradle python3 scripts/verify.py --group android`
in `/tmp/floatdesk-verify-af9kp6i0`. Collect both exit statuses and record completion.

Isolated Android verification finished 2/2, exit 0 (`/tmp/floatdesk-verify-bosdba2f`).
Integrated Rust format, tests, clippy, Python lint, format and native wiring passed.
Integrated JVM and Android checks continue.

Integrated Android verification passed 2/2 (Kotlin formatting and debug assembly/lint),
exit 0, logs `/tmp/floatdesk-verify-af9kp6i0`. Integrated default verification continues;
all checks through `jvm-gltf_lifecycle` have passed. Next: collect final default result.

M04 completion: integrated default `python3 scripts/verify.py` passed 37/37, exit 0,
logs `/tmp/floatdesk-verify-i3jis01e`. Integrated Android format/debug build/lint passed
2/2, exit 0, logs `/tmp/floatdesk-verify-af9kp6i0`. All 25 reviewed paths still match the
isolated copy byte-for-byte. No new check failures. The existing M00 Java smoke compile
defects remain deferred to M16; M04 preserved the listed smoke-visible public JVM signatures.

Headset observations: none. Ordinary-use confirmation of the refactored gesture paths,
desktop framing, settings navigation and diagnostics presentation remains covered by the
December refactor headset-verification issue. No headset installation, forced wake,
service restart, live release binary replacement or commit.

Exact restart: begin M05 in a fresh isolated copy of the latest integrated main tree.
Follow the runtime state, effects and composition extraction sequence and preserve the
completed M01–M04 modules and old evidence copies.

## Independent review of M04 (28 December 2026)

Compared M03 with M04 by the multiset of source lines and read the `MouseGestures.kt` diff in full.
Everything is a move or an extraction with the same control flow. Accepted without changes.

## M05 — integrated and verified (28–29 December 2026)

Snapshot and working copy: `~/.cache/floatdesk-refactor/m05/source` (its own repository, base
commit = integrated M04 tree). Reviewed patch `../reviewed.diff`, statement comparison
`../compare.txt`. Consulted the runtime report; its old copy was used as evidence only.

`WorkspaceRuntime.kt` went from 2,109 to 236 lines. State holders are in `WorkspaceRuntimeState.kt`,
effects in `WorkspaceRuntimeEffects.kt`, palm actions in `WorkspacePalmActions.kt`, panes in
`WorkspaceRuntimePanes.kt`, and the frame loop in `WorkspaceFrameLoop.kt` with its tracking,
pointer, overlay and follow steps in `WorkspaceFrame*.kt`. Four redundant `session != null` checks
are gone. No change to thresholds, saved keys, protocol, native statement order or frame boundaries.

Review: every old statement is accounted for by a rename, an extraction or a redundant check. The 20
effects register in the same order. Extracted composables are `@NonRestartableComposable`, so state
is read in the same scope as before. The largest frame-loop method went from 11,618 to under 1,500
bytecodes, below the size at which ART stops compiling a method.
The palm-editor source guard in `focus_interaction.py` reads the new files and is as strict as before.

Checks on the isolated copy: Kotlin compile, formatting, Ruff, native wiring, 31/31 JVM.
Checks on the integrated tree: Rust and Python 6/6 (`/tmp/floatdesk-verify-whk8ty1s`), JVM 31/31
(`shards.sh 5`). The first Android run failed: lint reached the 300 s limit while the JVM shards ran
beside it (`/tmp/floatdesk-verify-07sune_n`). Rerun alone: 2/2, exit 0
(`/tmp/floatdesk-verify-cmtgixap`). The limit itself was not changed.

Docs: new Runtime section in the architecture guide, new file names in open issues.
Headset: nothing observed. Ordinary use of palm actions, panes, follow and wake remains to be confirmed.

## M06 — integrated and verified (29 December 2026)

A pane keeps its authored depth when it is fixed, or when it is a popup or drag preview placed in front of the
panes it covers (`keepsAuthoredPaneDepth`). Fit, scale and pose now ask the same question. The scale of a flat pane
comes from the presented size and the canvas (`flatPaneScale`) and no longer from the previous frame, which made a
resized pane alternate between two sizes. Regression checks: `checkAuthoredPaneDepth`, `checkForegroundPaneScale`.

Integrated checks: Rust and Python 6/6 (`/tmp/floatdesk-verify-v6yypbz8`), JVM 31/31, Android 2/2
(`/tmp/floatdesk-verify-w3fbl9x6`). Commit `6eb1a23`.
Headset: nothing observed. To confirm in ordinary use: popup and drag-preview depth, and resizing a flat pane.

## M07 — integrated and verified (29 December 2026)

When a shell slot switched windows, the pane's cleanup reached only the new window's callbacks. The slot now
releases the old window's hover contact and drag state under its own key. Windows reported without a width or height
no longer reach mesh construction. Regression checks: `checkReleasedContacts`, `checkWindowsWithoutExtent`.

Integrated checks: Rust and Python 6/6 (`/tmp/floatdesk-verify-kc9ki7fv`), JVM 31/31, Android 2/2
(`/tmp/floatdesk-verify-20taj1qo`). Commit `a87e0fc`. Logs are kept in `~/.cache/floatdesk-refactor/logs/`.
Headset: nothing observed. To confirm in ordinary use: switching the window in a shell slot while pointing at it.

## M08 — integrated and verified (29 December 2026)

`PaneKeys` builds and reads every pane key, text unchanged. Removed a producer generation nothing read and a null check
that was always true. Integrated checks: Rust and Python 6/6, JVM shards all exit 0, Android 2/2. Commit `950b241`.

## M09 — integrated and verified (29 December 2026)

Pane calculations split by subject, with units and spaces documented; an unused method removed. Integrated checks: Rust and
Python 6/6 (`/tmp/floatdesk-verify-0w8n73hy`), JVM shards all exit 0, Android passed. Commit `498d137`.

## M10 — integrated and verified (29 December 2026)

`WindowMagnifierPanel` split into the steps of one run. The first integrated run passed host and JVM, but Android lint
failed (`/tmp/floatdesk-verify-37v7q4ti`): the panel's `@SuppressLint("RestrictedApi")` had not moved with its SceneCore
calls. It is back on the five declarations that now hold them. Compiling does not show this, so run `:app:lintDebug` on a
copy before integrating, and read `lint-results-debug.txt`, because the console prints only the first error.
`verify-integrated.sh` used to exit 0 when a stage failed; it now fails too.
Integrated checks after the correction: Rust and Python 6/6 (`/tmp/floatdesk-verify-re6ky4ff`), JVM shards all exit 0,
Android 2/2 (`/tmp/floatdesk-verify-yy085mwy`). Commit `d12ca50`.

## M11 — integrated and verified (29 December 2026)

Cursor, layout, palm, toolbar and corner-resize code split and documented. Integrated checks: Rust and Python 6/6
(`/tmp/floatdesk-verify-6jddgas4`), JVM shards all exit 0, Android 2/2 (`/tmp/floatdesk-verify-wpkst4ji`). Commit `546f3dd`.

## M12 — integrated and verified (29 December 2026)

A decoder whose configure, start or stop throws is now released, replaced after a bounded delay, and a keyframe is
requested. Regression check: `decoder_recovery`. Integrated checks: Rust and Python 6/6, JVM shards all exit 0, Android
2/2 (`/tmp/floatdesk-verify-84z2v4xh`). Commit `2710115`. Suspected and left alone: `queue()` loops while a codec accepts
no input without throwing, and `MonitorDecoder.stop()` joins for only 500 ms.

## M13 — integrated and verified (29 December 2026)

A compositor whose start times out or is interrupted ends its thread and frees its EGL objects. Regression check:
`compositor_startup`, which the old code fails. Integrated checks all passed; logs in
`~/.cache/floatdesk-refactor/logs/m13/`. Commit `5c8dcfb`.

## M14 — integrated and verified (29 December 2026)

A loop that was still handling a hello could reopen ports and decoders after a
disconnect, and a quick restart could leave two loops running. Each loop now
owns an epoch and changes the connection only while it owns it. A failed port
closes the others again. The new check is control_ownership.

Check `control_ownership`. Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m14/`. Commit `0378f01`.

## M15 — integrated and verified (29 December 2026)

A new frame size made main wait for the old stream, the old compositor and the
new one, up to several seconds. A separate thread does that now, in the same
order, and main installs the result. A capture that is retired meanwhile leaves
nothing running. The new check is capture_rebuild.

Check `capture_rebuild`. Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m15/`. Commit `9fb823d`.

## M16 — integrated and verified (29 December 2026)

Four smokes no longer compiled and one looked up a method with old parameters.
The device script has a compile-only mode that also checks reflected names, and
the android group runs it. The unused memoryBytes field is gone from the client.

The device smokes were compiled, not run. Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m16/`. Commit `61cefdc`.

## M17 — integrated and verified (29 December 2026)

Each has its own class, and DeskConnection keeps its public functions. The
control loop is an inner class with named steps, and the resource sampler is
split the same way. Packets, retry times, epochs, locks and pacing are
unchanged. The new check host_requests covers the extracted classes.

Check `host_requests`. Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m17/`. Commit `1371cc6`.

## M18 — integrated and verified (29 December 2026)

VideoCompositor keeps the thread, outputs and settings. The shaders and all GL
calls are the same: a scenario over every drawing path records 1,800 identical
EGL and GL calls before and after. The smoke reads the lookup texture from its
new place.

The call comparison ran with the fake GL of `checks/fake_gl.py`. Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m18/`. Commit `e45eea0`.

## M19 — integrated and verified (29 December 2026)

A capture's life, the layout of its frames and the pane that shows them are now
three files next to the pool, and the layout is parsed once per frame instead of
for every pane. Packets, the display status decoder and cursor assembly leave
Protocol. Wire values and extension rules are unchanged: old and new status
decoder agree on 3 million generated messages. New check: window_frames.

Check `window_frames`. Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m19/`. Commit `7aadbbd`.

## M20 — integrated and verified (29 December 2026)

A GStreamer pipeline that failed while running returned no samples and no error,
so the desktop stream stalled for good. Pulling now reports the error and the
stream worker reconnects. The bitrate share no longer overflows for very large
budgets. Decoding and cursor fragments leave control.rs, with one function per
packet; both decoders agree on 12 million generated datagrams. Wire values and
public interfaces are unchanged. Unreachable H.265 branches are gone.

Kept on purpose: unused protocol items. Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m20/`. Commit `53daa70`.

## M21 — integrated and verified (29 December 2026)

- A client that returns after a goodbye has a new generation, so it gets a
  keyframe at once instead of looking like the old client.
- The old cursor topology is removed before the new client is visible.
- A failed control loop still stops its workers and releases held input.
- A capture socket cannot be reused by another connection while it is shut down.

The control loop, shared state, binary packets, JSON messages, display changes
and the topology watch are separate modules. Messages on the wire, reply history,
the cursor lease and the lock order are unchanged.

Kept on purpose: keyframe requests from any peer, reply history across reconnects, the 2 s cursor lease. Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m21/`. Commit `a61e115`.

## M22 — integrated and verified (29 December 2026)

Eight window streams may run at once. A stream that panicked kept its slot for
good; the slot now frees itself. Connections and framing are separate from the
capture of one window. Only a failed composite with child windows is retried on
the next frame, as before. The resource sampler and core types are documented.

Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m22/`. Commit `f48ec29`.

## M23 — integrated and verified (29 December 2026)

Failed X requests now convert to an X11 error with `?`, so the same mapping is
no longer repeated 223 times. Requests, flushes, error texts and public paths
stay the same. The typing, cursor and monitor watchers are documented.

Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m23/`. Commit `ff8094f`.

## M24 — integrated and verified (29 December 2026)

A request without a reply reports its failure only when it is checked. The old
round trip hid it, so a refused restore deleted the only record of the original
screen size. Capture and `floatdesk doctor` also failed as a whole on a server
without DAMAGE, although full-rate capture was meant as the fallback, and a
failed start leaked the shared memory. Frame extents that a client sets to
absurd values no longer overflow.

check-x11-private.py runs the ignored X11 tests on private servers and is part
of the integration group.

The decoder check closed the host's socket before the client's, so it sometimes
saw a real connection reset. It now closes the client first.

The first integrated run failed in `decoder_recovery` because of a race in that check, see the last paragraph of the commit message. Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m24/`. Commit `578df13`.

## M25 — integrated and verified (29 December 2026)

The catalogue is sampled twice a second, so it can list a window that is gone.
One such row made the VRoid dropdown of another window disappear. Only the
vanished row is now skipped.

The file is split into catalogue, shell windows, grouping rules, companions,
bounds, occluders, actions and KWin scripting. Grouping rules, messages to the
window manager, JSON and test paths stay the same.

Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m25/`. Commit `18c93bf`.

## M26 — integrated and verified (29 December 2026)

A suspected freeze of partial captures does not exist: with the reporting level
in use, the X server names the whole root window for every change, so each
notice clears the damage. A test now covers this with real pixels, and the code
explains it. The damage filter is unchanged.

Shared memory, scaling, the atlas and window capture have their own files, and
both readback paths share one function. Pacing and request order stay the same.

Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m26/`. Commit `07df56b`.

## M27 — integrated and verified (29 December 2026)

After "Disable virtual screens", a rotated virtual screen could not be restored,
and with it none of the others: its mode was looked up with the sides swapped.
The rotation is now saved and restored. Files of older hosts still load. An empty
XDG_STATE_HOME now means the default directory instead of the current one.

Parsing, arrangement rules, Plasma, single changes, status and the saved layout
have their own files. Commands to xrandr and kscreen-doctor, their order and all
messages were compared with the old code on random sequences of changes. The
touchpad uses the names of the kernel's event codes.

Integration group 8/8 and `check-mouse-x11` on the copy. A real virtual screen was not switched. Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m27/`. Commit `8531272`.

## M28 — integrated and verified (29 December 2026)

MonitorMesh.kt keeps the mesh and its mapping between flat image and surface. Ray
hits, collider patches, the optional picture shift, and helpers for the viewer
have their own files, and vector arithmetic without poses is in VectorMath.kt.
Clipping the video around cutouts is divided into small functions. Comments name
the coordinate space and the unit.

Results are unchanged: 3000 random meshes with hits, patches, frames and cutouts
were compared with the old code bit for bit. A check now covers an unusable
minimum radius.

The nine first check failures were source lists without the new `VectorMath.kt`. Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m28/`. Commit `f4aa9ac`.

## M29 — integrated and verified (29 December 2026)

MonitorWarp keeps the native surfaces of the desktop. Handling its input,
choosing the curve's focus and building the video shape have their own files.
400 random sessions gave the same native calls in the same order as before.

These native calls had no journal line before them: the pointer of a curved
collider, blending and scale of the desktop surfaces, visibility and parent of
the guides, layout marker and axes, their teardown, and the parent of the frozen
picture. A new check runs the guide renderer and requires a line for each call.

That check also found an error. An edge of a grab outline that shrank to nothing
was hidden and never shown again.

Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m29/`. Commit `fe191ca`.

## M30 — integrated and verified (29 December 2026)

The desktop scene is divided into one desktop, its frame loop, input policy, canvas ticket and cutouts. The two-hand grab is divided into hands, placement math and pair state. An unused map is gone.

Compared with the original code on random sessions: guides 871,059 lines, two-hand state 489,975 lines, frame loop with input and surface callbacks 5,375,782 lines, all identical; small deliberate changes were detected. New check `desktop_surface_ticket`. Host, JVM and Android checks on the integrated tree passed; logs in
`~/.cache/floatdesk-refactor/logs/m30/`. Commit `0054c9b`.

## M31 — integrated and verified (29 December 2026)

Comments were added to the remaining main types and functions; that commit (`08926da`) changes comments only.

Final review of the difference from the baseline `1fd20eb`: every constant and string that appeared or vanished in client and host was traced, and none is a changed threshold, timing, saved key or protocol field. The review covered constants, tests, documents and the handoff's list of suspicions, not a second reading of every moved line; those were reviewed module by module.

One suspicion from the handoff was confirmed and fixed (`bf76816`): disabling the virtual screens again after a partial failure forgot the screens that were already off. `check-virtual-screen-power` fails with the old binary. Suspicions that remain are in the open issues.

Two host checks failed at first, both because of the checks. `check-gaze-focus` counted compilation in its 25 s limit. `check-static-stream` could kill its own X server by closing a pipe early; 1 of 6 runs passed under load before the correction, 8 of 8 after it.

On the final source: host 6/6, JVM 39/39, Android 3/3, integration 8/8, private X11 tests 17/17, `check-mouse-x11` and `check-static-stream` passed, no broken documentation links. Logs in `~/.cache/floatdesk-refactor/logs/m31b/`.

The live host process and its binary (24 December, SHA-256 `564beea8…`) and the six old copies are unchanged. Nothing was observed on the headset. No module remains.

## Post-refactor release review (29 December 2026)

Rechecked the final report, M31b verification logs and host artifact against the integrated
source. Every tracked host source, Cargo manifest and lockfile matches the copy that passed
the 8/8 integration checks. The live host binary was still the 24 December build.

Confirmed three code defects and corrected them:

- A shell companion owner used its contact key for the submitted geometry lookup.
  `PaneKeys.submitted` now resolves the presented shell key while maintaining the original
  owner identity and detached companion behavior.
- The palm edit focus gate now blocks focus while the edit session survives loss of the
  live panel.
- Desktop decoder input starvation now enters the existing replacement/backoff path after
  the 500 ms input deadline already used by window decoding.

Targeted `focus_interaction` passed in `/tmp/floatdesk-verify-egiy8_6x`; targeted
`decoder_recovery` passed in `/tmp/floatdesk-verify-3xka2ogr`. The tests exercise shell
registry lookup, focus gating without a palm panel, and a codec that accepts no input without
throwing. Updated architecture, open issues and the completed-refactor guidance in AGENTS.md.
Integrated default verification is running in `/tmp/floatdesk-verify-26ll2oyn` and Android
verification in `/tmp/floatdesk-verify-spu5e904`. Prior host binary, headset APK and workspace
files backed up privately in `.agent-artifacts/deploy-20261229/`. ADB recovered the Galaxy XR
after restarting the server. No deployment yet. Next: collect the integrated verification
results, deploy the verified host and Android build, and observe ordinary startup.

Release approval and live test (29 December 2026): focused regressions passed and
Android verification passed 3/3 (format, assembly/lint, smoke compilation), exit 0.
The final host artifact was built and integration-tested in the M31b copy and its host
inputs match the integrated source. Activated the host binary with SHA-256
`ae9ec1d817de4cbe0760bf00223d6afa10a049f011d652ce596decd263b19988`
and installed the Android APK with SHA-256
`b8b301bfc6865c09f58eed0b3a06ac049befad1da0ac6af288d91d8df8622d3d`
using `adb install -r`. The existing package signing certificate matches. The host
service is active with PID 3227611 and no restarts; its running executable matches the
approved artifact. Client PID 30959 launched, connected to the host, entered Full Space,
reacquired tracking, and logged continuing decoded frames and live compositor readiness.
This is a startup/log observation; wearer-visible rendering and interaction remain to
be confirmed in ordinary use. Rollback artifacts are in
`.agent-artifacts/deploy-20261229/`. The broader default rerun was still in progress at
deployment, with no failure reported; its logs are in `/tmp/floatdesk-verify-26ll2oyn`.

On 29 December the wearer confirmed that the headset is working as before and requested
committing and synchronizing the integrated refactor.
