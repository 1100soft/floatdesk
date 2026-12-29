# Sequential refactoring implementation plan

This is the active work queue for the remaining Floatdesk refactor. The
[original handoff](../REFACTORING_HANDOFF.md) and [area reports](subagents/) retain the detailed
investigations, evidence, copy locations and owner decisions from 24–25 December. The queue below
replaces the old six-area implementation schedule. It follows the product contract in
[AGENTS.md](../AGENTS.md) and the current docs.

## Execution instructions

An implementation agent takes **one module at a time**, in numerical order. Finish, verify and
integrate it before starting the next module. A module is a bounded patch with its own outcome and
checks. If a module grows beyond the available session, complete a coherent substep, record its
state and resume that module in the next session. For modules listing several files or responsibilities,
process them in the listed order, running targeted checks and recording a restart point after each
cohesive extraction. This keeps completed work recoverable if a session ends. Avoid starting several
unrelated changes in one turn.

- Read the current root AGENTS.md, architecture, requirements and open issues, plus crash routes
  for native or wake work. Read the relevant area report sections below before editing. Copy
  versions of the docs and the old external BRIEF.md are historical. Follow this plan for sequencing
  and the current root rules for implementation.
- Use an isolated working directory based on the **latest integrated tree**, including its
  uncommitted and untracked source changes. A git checkout of HEAD alone omits the package moves
  and documentation rewrite. Exclude generated output, local build caches, private artifacts and
  unrelated worktrees from the source snapshot. Keep the original six copies and their evidence
  intact. Review their tracked, staged and untracked changes against `1a8adcd` before selectively
  reusing source. Treat their old patches as proposals with the recorded failure modes.
- Work on the named module and its necessary callers and tests. Preserve all earlier accepted
  modules. Check current callers and scripts before changing a public name, reflected field,
  log string, saved key or protocol field. Keep behavior stable except for the identified fixes.
  Keep source moves separable from fixes in the diff and report.
- Read the full relevant code before extracting it. Use cohesive files and named steps with
  explicit state ownership. Aim for roughly 600 lines per file and 80 per function where cohesion
  permits. Document substantive files, classes and functions with purpose, callers, constraints,
  units, coordinate spaces, thread ownership and error behavior as applicable. Use existing
  patterns, explicit Kotlin imports and meaningful names. Avoid new dependencies and gratuitous
  wrappers. Search production, tests, Java smokes and scripts before removing code.
- Maintain effect keys, native statement order, frame boundaries, lock order and gesture timing.
  For an identified bug that requires a change to thread ownership or operation order, test and
  describe that exact change. Never weaken an existing check. Keep native journaling, the mesh
  gate and serialized surface transactions intact.
- The isolated integration suite may use private test X servers as specified in AGENTS.md.
  Implementation checks should use pure or local test doubles where possible. No production
  service restart, release binary replacement, real-display experiments, headset installation,
  forced wakes or repeated wearer stress runs are part of this queue. Never start a real
  DeskConnection in a JVM check, as discovery broadcasts to the live host.

### Module completion gate

1. Review the module's complete diff against its starting snapshot, including new files. Record
   why each behavior change is authorized and what test exercises it.
2. Run the listed targeted checks while iterating. For Kotlin changes update every affected
   `production(...)` source list in the harness and any native wiring checks. Run the format tools
   on changed sources. Use `python3 scripts/verify.py --group jvm --only jvm-<name>` for a named
   check, repeating `--only` as needed. Use the current tree's script, which discovers new JVM checks.
3. After the targeted checks pass and the diff is reviewed, integrate only the reviewed module
   paths/hunks, including untracked source files. Recheck main tree status and compare the starting
   files before applying. Resolve overlaps with current code. Never overwrite another agent's edits,
   reset a copy, stash or commit unless the owner asks.
4. Verify the integrated module with `python3 scripts/verify.py` and, for Android changes,
   `GRADLE_USER_HOME=$HOME/.gradle python3 scripts/verify.py --group android` outside the sandbox.
   These cover Rust format, tests, clippy, Python lint/format/native wiring, JVM checks, Kotlin
   formatting, Android debug build and lint. Keep the emitted log directory and record results.
   Run required isolated host integration cases for host changes when applicable. If a pre-existing
   unrelated check fails, record the baseline evidence and remaining failure. A change-induced
   failure keeps the module open until repaired.
5. Update the live architecture guide and checks README when paths or descriptions change. Update
   open issues when evidence changes. Change requirements only for an authorized behavior change.
   Preserve history and record crashes under crash history. Record headset verification separately.
6. Update [progress](PROGRESS.md) immediately after verification or interruption. Include exact
   remaining step, edited paths or patch location, starting revision/snapshot, commands and results,
   any dependency or blocker, and documentation status. Completion means integrated and verified,
   with recorded limitations. Report unresolved issues with current file and line references.

## Queue and model selection

The difficulty ratings estimate reasoning complexity and regression risk. Use them to select a model
before launching each batch.

| Difficulty | Suggested model capability | Typical work |
| --- | --- | --- |
| Moderate | General-purpose or mid-tier coding model | Bounded fix, validation, mechanical cleanup or test orchestration |
| Hard | Strong coding and reasoning model | Multiple interacting files, compatibility constraints or substantial refactoring |
| Very hard | Most capable reasoning model available | Concurrency, native lifetime, persistent data, numerical parity or complex state ownership |

Each module has its own copy-ready prompt below its heading. Start a fresh agent session for the
next module when the previous one is integrated and verified. The prompts refer to this file for the
full implementation scope and completion gate.

| Module | Work | Primary area | Difficulty |
| --- | --- | --- | --- |
| M00 | Re-establish baseline and check coverage | Integration | Moderate |
| M01 | Recover and harden workspace persistence | Runtime | Very hard |
| M02 | Live palm editor state | Runtime | Moderate |
| M03 | Gesture loop failure and release paths | Runtime | Very hard |
| M04 | Workspace placement and input/settings helpers | Runtime | Hard |
| M05 | Runtime effects and composition | Runtime | Very hard |
| M06 | Transient popup foreground clearance | Pane | Hard |
| M07 | Shell slot cleanup and invalid dimensions | Pane | Moderate |
| M08 | Pane identities and unused state | Pane | Moderate |
| M09 | Magnification geometry and state | Pane | Hard |
| M10 | Native pane presentation | Pane | Very hard |
| M11 | Supporting pane, layout, cursor, palm and toolbar code | Pane | Hard |
| M12 | Finish decoder recovery | Net/media | Very hard |
| M13 | Compositor startup timeout | Net/media | Hard |
| M14 | Video port rollback and control-loop ownership | Net/media | Very hard |
| M15 | Window capture rebuild lifetime | Net/media | Very hard |
| M16 | Java smoke and telemetry compatibility | Net/media | Moderate |
| M17 | DeskConnection control and presentation ownership | Net/media | Very hard |
| M18 | VideoCompositor structure | Net/media | Very hard |
| M19 | Window capture and protocol structure | Net/media | Hard |
| M20 | Host protocol and media fixes | Session | Hard |
| M21 | Host session lifecycle and routing | Session | Very hard |
| M22 | Host window streaming and session documentation | Session | Hard |
| M23 | X11 connection, pointer and layout notifications | Platform | Hard |
| M24 | X11 void-request handling and capture fallback | Platform | Very hard |
| M25 | X11 window catalogue and grouping | Platform | Hard |
| M26 | X11 capture structure and damage investigation | Platform | Very hard |
| M27 | X11 monitor pool structure | Platform | Hard |
| M28 | Restore and split geometry safely | Desktop | Very hard |
| M29 | Desktop native journal and warp | Desktop | Very hard |
| M30 | Desktop scene and manipulation | Desktop | Very hard |
| M31 | Integrated verification and final report | Integration | Hard |

## M00 — Re-establish baseline and check coverage

**Difficulty** — Moderate. Test orchestration and retaining a reproducible snapshot.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M00 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Establish the current baseline, preserving all six old copies. Reuse the recorded default checks if the source matches, then complete the remaining build, smoke compile and isolated integration checks. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Start from the current main-tree contents. Record status and recent history, the six copy statuses
and their staged/untracked changes. Record test inventory and current failures using default and
Android verification in an isolated current-tree copy. Preserve existing artifacts and logs. Capture
the Java smoke compile baseline separately from device execution. Establish which script and test
paths are consumed by verification, including manually run `check-mouse-x11.py` and
`check-static-stream.py`. Record the initial release/integration baseline in an isolated copy where
available. Keep the live binary untouched. Exit with a reproducible starting snapshot, results and
known baseline failures. The earlier logs and copy checks are summarized in handoff sections 4 and 7.

## Runtime modules M01–M05

Read the [runtime report](subagents/runtime-2026-12-25-opus-interrupted.md), particularly sections
4–5, 12–13 and the tick-order inventory in section 3. The runtime copy contains a partial store fix.
Other runtime work was unstarted.

### M01 — Workspace persistence

**Difficulty** — Very hard. Data-loss risk, legacy migration and unfinished JSON recovery.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M01 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Finish workspace persistence recovery, review the interrupted store patch and test damaged files, archives, subsequent saves and legacy round trips. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Review `WorkspaceStore.kt`, `WorkspaceJson.kt`, `LayoutRecordJson.kt`, new
`WorkspaceMigration.kt` and `checks/workspace_store.py` from the old copy. Add the missing
`DeskLayout.kt` source to the check, repair JSON substitutes or use faithful Android JSON sources,
and resolve all ten store regression hypotheses in the handoff section 8.5. A damaged row or field
costs only that row or field. Isolate malformed layout history from the workspace. Archive a wholly
unusable workspace before any overwrite. A failed save must leave the previous file intact. Keep
all keys/defaults, normal layout history selection and legacy migration semantics.
Acceptance: null row, wrong history entries type, unreadable workspace and subsequent saves,
normal/legacy round trip, valid peer data retained, archive contents intact. Run `workspace_store`,
`workspace_regressions`, `screen_arrangement` and relevant placement checks. Confirm no persisted
viewer reference, units or computed origin. Document persistence and repair rules.

### M02 — Live palm editor state

**Difficulty** — Moderate. A localized Compose state-capture regression with input tests.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M02 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Fix the stale palm-editor state captured by the gesture loop, and test input blocking across editor transitions. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Fix the stale composition-time `palmEditing` capture in `WorkspaceRuntime.kt`. A loop tick must read
the current editor state, including when the hand turns away. Change focus gating only if the
contract requires it. Report the unresolved pause/root-null panel clearing behavior if still present.
Acceptance: transition into and out of editing without effect restart, Hand Mouse and window drag
blocked during editing. Run gesture, mouse, focus and panel input checks with a regression case.

### M03 — Gesture loop failures

**Difficulty** — Very hard. Cancellation, frame skipping and held-input cleanup interact.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M03 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Fix gesture-loop save and pose-conversion failures, ensuring held input is released on skipped frames and cancellation propagates. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Localize store save failures and pose-conversion failures to their respective operations. Log write
failures, skip conversion-failed frames, release held buttons on skip including null host points,
and propagate cancellation. Preserve the tick order, with no broad loop-body catch.
Acceptance: a failed write or pose conversion leaves future ticks functional, releases held input on
skips, and cancellation still cancels. Run `gestures`, `mouse_gestures`, `hand_snapshot`,
`hand_quality`, `workspace_regressions` and failure-specific regression checks.

### M04 — Workspace and input helpers

**Difficulty** — Hard. Several independent extractions share model, gesture and UI dependencies.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M04 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Split the workspace placement, input, settings and diagnostics helpers at the approved boundaries, preserving their APIs and behavior. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Split `WorkspacePlacement.kt` into depth policy, origin transforms and desktop framing;
`WindowInteraction.kt` into snapping, grab controller and ray; `MouseGestures.kt` into named update
steps and pinch frame buffering. Extract cohesive settings pages in `MonitorManagerPanel.kt` and
separate diagnostics canvas/glyph rendering from `DiagnosticsOverlay.kt`. Keep smoke-visible
`DiagnosticsCanvas`, `HudGlyphTexture`, `hudSurfaceLayout`, workspace types and APIs. Keep
`PinchPolicy` values. Run workspace, focus, gesture, mouse, screen arrangement and diagnostics
geometry checks as each extraction lands. Document the remaining input, tracking, workspace,
settings and diagnostics source files.

### M05 — Runtime composition

**Difficulty** — Very hard. Compose effects, state capture and tick ordering are tightly coupled.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M05 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Restructure WorkspaceRuntime into cohesive state, tick and composition sections while preserving effect keys, frame order and session-only viewerReference. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Extract cohesive state holders, palm actions, tick steps and pane composition in
`WorkspaceRuntime.kt`. Remove the four proven redundant session checks; preserve effect keys,
composition order, capture semantics and the section 3 tick ordering. Keep `viewerReference`
session-only and document its current readers. Retain saved `window_grab_mode` and `focus_mode`.
Run the full JVM suite and native wiring, build/lint. Compare the tick and composition sequences
before and after. Document runtime ownership and remaining headset-dependent issues.

## Pane modules M06–M11

Read the [pane report](subagents/pane-2026-12-25-opus-interrupted.md), especially the owner
decisions and proposed fixes in sections 1 and 5. No source edits landed in the pane copy.

### M06 — Popup foreground clearance

**Difficulty** — Hard. Depth policy and submitted geometry must agree across fit paths.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M06 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Fix foreground clearance for transient shell popups and drag previews while preserving authored pane depth, and add regression coverage. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Correct the `fixed` shortcuts in `WindowMagnifierPanel.kt`: authored panes keep their radial depth,
while shell popups and drag preview clear overlapping magnifier, reference and panel canvases.
Make the policy explicit in a pure predicate and use it consistently in every fit path. Keep
companion depth as approved. Acceptance: JVM coverage for authored and transient panes, including
drag preview and overlapping entire canvas. Run `focus_interaction`, `magnifier_transition`,
`curved_resize`. Actual depth remains a headset observation.

### M07 — Slot cleanup and invalid sizes

**Difficulty** — Moderate. Two localized regressions involve slot identity and input validation.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M07 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Fix shell-slot cleanup to use its registered window identity, then reject invalid popup sizes before mesh creation. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Use the registered old window identity when a shell slot disposes, clearing its hover and moving
state with the correct `system:` key. Guard nonpositive popup sizes in child pane ordering and
shell popup paths before mesh creation. Keep list-position shell slots and existing allocation
lifetime. Acceptance: recycled slot cleanup and zero/negative sizes tested independently.
Run focus, panel input, magnifier transition and native lifecycle checks.

### M08 — Pane identities and approved removals

**Difficulty** — Moderate. Mechanical cleanup with pane-key and positional-constructor compatibility.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M08 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Centralize pane keys with identical strings, remove the approved unused generation field and simplify the toolbar condition. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Remove unused `SubmittedPane.producerGeneration` with positional construction updates (search all
checks) and preserve the parsed `producer_generation=` log text. Simplify the toolbar mesh null
check. Centralize pane key construction and conversion in `PaneKeys.kt`, preserving byte-for-byte
strings and distinct keys for window, menu, popup, system, shell, detached and reference.
Keep runtime consumers compatible. Test every key and the conversion, run focus, magnifier
transition and cursor/gesture coverage. Record any minimal surface edit.

### M09 — Magnification geometry and state

**Difficulty** — Hard. Geometry, hit mapping and saved placement have shared numeric constraints.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M09 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Decompose WindowMagnification into cohesive state, geometry, clearance, mapping, placement and drag sections without changing their calculations. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Split `WindowMagnification.kt` into state machine, frame/projection, foreground clearance, hit and
content mapping, saved placement, companions and drag by the cohesive boundaries in the report.
Keep all numeric and placement semantics. Update check source lists and run focus, geometry,
magnifier, resize and gesture checks. Document coordinate spaces and identity ownership.

### M10 — Native pane presentation

**Difficulty** — Very hard. Native lifetime, presentation and Compose effect sequencing are crash-sensitive.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M10 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Split WindowMagnifierPanel by moving cohesive native presentation blocks, preserving awaits, journal lines, effect keys and lifecycle gates. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Split `WindowMagnifierPanel.kt` by moving cohesive effect blocks with identical frame boundaries,
awaits, keys, journal lines and native order. Preserve submitted geometry and lifecycle gates. Update
`scripts/check-native-wiring.py` if shape assignment moves. Run `native_surface_lifecycle`,
`native_updates`, `native_journal`, `magnifier_transition`, `curved_resize` and wiring.
No headset claim from JVM results.

### M11 — Supporting pane code

**Difficulty** — Hard. Multiple related UI and manipulation files share geometry and identity rules.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M11 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Refactor and document the remaining pane, layout, cursor, palm and toolbar files, preserving the owner-approved behavior and reporting unresolved headset issues. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Shorten and document `PaneCornerResize.kt`, `LayoutAdjustment.kt`, `PalmMenu.kt`,
`WindowActionsMenu.kt`, `CursorTopology.kt`, `WindowToolbarState.kt` and remaining pane, cursor,
layout, palm, toolbar files. Keep the exact `video.transformPoseTo(pose, parent)` check contract.
Remove only proven unused bindings; expand wildcard imports. Report shell owner-key mismatch,
flat resize alternation, companion scale and shell list-position slot concerns with evidence. The
owner reserved companion scale and slot lifetime changes for later. Run related checks and all JVM
checks after the extractions.

## Net/media modules M12–M19

Read the [net/media report](subagents/netmedia-ad410e25-95ff-4872-a46e-a92e97483ce1.md), particularly
sections 4–5, reflection/log inventories, and 12. Use the partial decoder patch only after review.
Keep DeskConnection's public face and smoke-visible names or deliberately update the smokes.

### M12 — Decoder recovery

**Difficulty** — Very hard. Codec failure recovery, resource ownership and retry behavior require careful tests.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M12 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Review and finish the interrupted decoder recovery work, including bounded retry, keyframe requests and codec release on failure. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Review the old copy's rename `H264.kt` to `MonitorDecoder.kt`, new `DesktopCodec.kt`,
`AvcCodec.kt`, `LumaDump.kt`, `RtpReorder.kt` and changes to window decoder/retry/depacketizer.
Preserve intended decode behavior apart from failure recovery. Release failed codecs, bound retries
(500 ms–5 s as proposed, validate against existing retry policy), request a keyframe, release after
configure/start/stop exceptions. Test using `decoder_recovery.py` with fake platform types and
loopback RTP, including window codec failures. Run `rtp`, `annex_b`, build and full JVM checks.
Review backoff/drop/idle behavior and parsed logs.

### M13 — Compositor startup timeout

**Difficulty** — Hard. Initialization timeout cleanup must handle late completion and EGL ownership.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M13 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Fix VideoCompositor initialization timeout cleanup, including the late-completion case, and test the affected resource lifetime. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Fix `VideoCompositor` timeout cleanup so the init thread and resources retire on failure, including
late completion. Keep EGL ownership and normal startup. Regression check `compositor_startup.py`
or equivalent with controlled timeouts and initialization failures. Run `frame_coalescing`,
`native_surface_lifecycle` and smoke compile if signatures change.

### M14 — Socket rollback and control ownership

**Difficulty** — Very hard. Socket rollback, stale epochs and concurrent control loops can race.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M14 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Fix partial video-port rollback and control-loop ownership across disconnects and quick restarts, testing races with local doubles. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Fix partial video port reopen rollback and stale hello after disconnect. A quick restart must create
one owning control loop and stale epochs cannot reopen sockets or decoders. Test partial failure,
late hello and rapid stop/start through local socket/decoder doubles, with no real discovery.
Preserve lock order and epoch checks. Run `connection_health`, `host_discovery`,
`monitor_management`, `display_requests` and lifecycle regression coverage.

### M15 — Window capture rebuild lifetime

**Difficulty** — Very hard. Moving blocking work off main changes concurrent producer lifetime.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M15 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Fix WindowCapturePool rebuild blocking and retirement races while keeping SceneCore operations on main and preserving producer-detach ordering. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Confirm and fix blocking `WindowCapturePool.rebuild` on main. Stop old producer and detach outputs
before replacement attaches, move blocking work off main, and handle retirement during rebuild
without leaking a new video or compositor. Preserve SceneCore operations on main and surface
transaction behavior. Test ordering, nonblocking main path, and retire/rebuild races in
`capture_rebuild.py` or equivalent. Run magnifier transition and native lifetime checks.

### M16 — Smoke and telemetry compatibility

**Difficulty** — Moderate. Compile and reflection repairs plus bounded telemetry cleanup.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M16 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Repair the Java smoke build and reflected control method, preserve required smoke hooks, and make the approved telemetry cleanup. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Repair the four baseline javac failures (FocusRect import, workspace parser calls and five-argument
Lease.update), and the reflected `onHello` arity in ControlRecoverySmoke. Verify reflected names from
the report against built classes. Keep `onBasePresented`, document smoke use. Remove only approved
`memoryBytes` with positional calls updated; retain available memory. Document FarChildGap equality.
Compile all Java smokes against matching debug classes and Android jar without adb. Run focus and
protocol checks. Device smokes remain pending.

### M17 — DeskConnection ownership

**Difficulty** — Very hard. Connection ownership, locks, epochs, thermal pacing and native submission share state.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M17 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Split DeskConnection into coherent responsibilities while preserving public entry points, connection epochs, threading and native submission pacing. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Extract focused control-loop, video/socket, native submission gate, focus/action/display request
and cursor/typing/telemetry responsibilities as appropriate to the resulting code. Keep public
entry points, thermal pacing, epochs, thread ownership, locks and reflected names. Run connection,
host discovery, display, pointer, monitor, native update and smoke compile checks. Document current
ownership and small net helpers; split LocalResources sampling steps if needed.

### M18 — Compositor structure

**Difficulty** — Very hard. EGL and GL ordering, context ownership and smoke hooks must remain correct.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M18 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Split VideoCompositor by rendering responsibilities, preserving GL/EGL call order, thread ownership and required smoke access. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Extract EGL setup, shader and video pass, detail layer, ink, key labels, and presentation statistics.
Keep handler/target/swaps and lookupTexture accessible to smokes or update reflection deliberately.
Compare GL/EGL call traces with controlled stubs before/after; keep GL thread and call order.
Run compositor-related JVM checks, javac, reflection and native wiring. Document shader/crop spaces.

### M19 — Capture and protocol structure

**Difficulty** — Hard. Capture lifetime and shared protocol decoding require compatibility review.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M19 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Restructure WindowCapturePool and Protocol, preserving capture lifetime, wire values, extension parsing and client interfaces. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Split `WindowCapturePool.kt` into source lifetime and layout/crop responsibilities where useful,
and `Protocol.kt` into packet decoding and cursor assembly. Preserve wire values, monitor status
extension rules and all existing signatures used by the client. Update production file lists.
Run `monitor_management`, `display_requests`, `pointer_protocol`, `pointer_dispatch`, `rtp`,
`magnifier_transition`, all JVM and smoke compile checks. Finish remaining net/media headers and
explicit imports. Correct checks README including new reorder file.

## Session modules M20–M22

Read the [session report](subagents/session-protocol-host-2026-12-25-opus.md), sections 5–10 and the
interface/lock review in handoff section 8.1. The old copy contains a broad split already. Extract
reviewed coherent changes by module, keeping intermediate builds compilable. If a patch crosses
module boundaries, port the minimal equivalent change first and keep the rest for its module.

### M20 — Protocol and host media fixes

**Difficulty** — Hard. Wire compatibility, encoder errors and arithmetic edge cases cross crate boundaries.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M20 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Review and integrate the approved host protocol and media fixes, preserving existing wire and serialized interfaces and their meaningful tests. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Review the bitrate overflow fix and unit test, control codec split/tests, RTP changes, and
GStreamer error propagation test. Preserve VERSION 1 and existing public/serialized interfaces by
default. Retain FrameMeta, workspace module, cursor helpers, serde and always-null timing fields
unless an explicitly authorized compatibility decision permits removal. Review desktop mask and
encoder cleanup, retaining meaningful tests. Confirm decoder parity using existing evidence and
deterministic tests. Run Rust verification and `monitor_management`, `pointer_protocol`, `rtp`.
Document wire behavior and any deferred cleanup decision.

### M21 — Session lifecycle and routing

**Difficulty** — Very hard. Session generations, worker teardown, lock order and peer authorization interact.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M21 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Finish the host session lifecycle and routing changes, adding regression coverage for reconnect generation, cursor-state ordering and shutdown failures. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Integrate reviewed session orchestration, shared state, datagram, pointer, display, messages and
topology changes. Add tests for monotonic generation across goodbye, clearing cursor state before
publishing new client, shutdown on run error, capture socket lifetime and port arithmetic. Preserve
peer authorization, cursor lease, reply history, keyframe handling and lock order. Review overflow
behavior and log parsers. Run Rust checks and the three cross-protocol JVM checks. Use isolated
integration for reconnect/render/display checks where applicable; preserve prior comparison logs.

### M22 — Window streaming and session documentation

**Difficulty** — Hard. Streaming retry boundaries, slot ownership and a broad interrupted patch.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M22 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Finish host window streaming and remaining session documentation, preserving retry boundaries, payloads, public platform calls and slot lifetime. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Integrate the window slot RAII fix and window stream separation. Preserve next-frame retry boundary
for companion capture vs background/panel failures, session validation, payload and cursor paths.
Retain public platform calls. Review window/stream encode_payload size, cursor_map test moves,
receiver, resources, remaining media/core/main changes and rustdoc. Run Rust checks, cross-protocol
JVM checks and applicable isolated host integration. Document the accepted session structure and
leave suspected issues with evidence. No need to rerun the historical compare harness if existing
evidence and targeted tests suffice.

## Platform modules M23–M27

Read the [platform report](subagents/platform-x11-refactor-2026-12-25.md), especially public API
inventory, sections 5–6 and test paths in section 10. The original copy's three files are unwired.
Keep current session interfaces, FocusWindow JSON omissions, atlas tuple types, grouping exceptions
and existing exact test paths.

### M23 — X11 foundation

**Difficulty** — Hard. Unwired modules must retain X11 flush semantics, public paths and exact tests.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M23 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Recover the X11 link, mouse and layout-notice split, restoring required flushes and test paths while preserving public re-exports. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Wire or re-extract `link.rs`, `mouse.rs`, `layout_notice.rs`; remove duplicate inline definitions,
restore pointer and notification flushes, property read lengths and layout notification test guard.
Keep `platform::x11::pointer_device_tests::buttons_drag_timeout_and_drop_release` and
`platform::x11::notification_checks::unchanged_framebuffer_still_notifies_layout_consumers`.
Keep public re-exports and error conversions coherent. Run Rust checks, compare test inventory and
applicable private input/layout checks.

### M24 — Checked X requests and fallback

**Difficulty** — Very hard. X11 extension fallback and partial resource failures need precise reproduction.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M24 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Fix checked X11 request handling and capture fallback without DAMAGE, and investigate the specified resource-cleanup hypotheses with failure tests. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Fix confirmed dropped void-request errors with cookie checks; preserve roundtrips used for waiting.
Handle absent DAMAGE in capture and doctor with existing fallback/diagnostic semantics. Reconfirm
SHM mapping leak and frame extent overflow before fixing. Test checked request failures, absent
extension on private Xvfb and resource cleanup with appropriate failure injection. Run Rust and
isolated capture/display checks. Do not change damage filtering in this module.

### M25 — Window catalogue and grouping

**Difficulty** — Hard. A large catalogue module with application-specific grouping and API contracts.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M25 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Fix vanished catalogue rows hiding dropdowns and split the X11 window catalogue into cohesive modules, preserving grouping rules and public paths. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Fix vanished catalogue rows hiding live dropdowns with a private-Xvfb regression. Split windows
into catalogue, grouping, frame bounds, companions, shell observers, actions, KWin script,
occluders and tests. Preserve Thunderbird, Brave, Bitwarden, Blender and VRoid behavior, FarChildGap
and all session-facing paths. Keep windows::tests paths and FocusWindow serialization; avoid
collapsing geometry reads unless semantics agree. Run Rust and private catalogue/grouping/gaze
checks. Report remaining observer and stale-row concerns.

### M26 — Capture and damage

**Difficulty** — Very hard. The suspected damage bug is unproved and capture pacing is sensitive.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M26 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Re-prove the suspected XDamage subrect freeze, fix it only if confirmed, and safely restructure X11 capture with unchanged pacing and readback order. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Re-prove the suspected subrect XDamage freeze in a corrected private test that records
DamageNotify.area; the earlier test failed on its outside-rect assertion. Only if confirmed, fix
root cause and test capture pixel changes inside/outside the rect. Split capture, SHM,
render target, window capture, atlas and tests with unchanged pacing. Preserve atlas tuple shape
and readback order. Run Rust checks, private KWin capture, third-output and static-stream tests.
Report inconclusive behavior instead of changing filtering on speculation.

### M27 — Monitor pool and platform cleanup

**Difficulty** — Hard. Monitor power, layout restoration and command-order compatibility are intertwined.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M27 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Split the X11 monitor pool and complete platform cleanup, preserving refresh semantics, supported actions and display-command ordering. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Split monitor pool output/parse, layout, Plasma, status and power responsibilities while retaining
paths and ordering. Confirm suspected state-dir, power restore and arithmetic issues first. Keep
the lowest positive refresh semantics, action values accepted on both protocol paths, and XRandR
and kscreen command order. Finish proven dead code, names and docs throughout platform and
touchpad. Run Rust checks, test inventory comparison, isolated virtual-screen power/display
checks and private tests listed in the report. Leave live-display and device-only checks pending.

## Desktop and geometry modules M28–M30

Read the [desktop report](subagents/desktop-2026-12-25-opus-interrupted.md), sections 2, 4–5 and
9. The old copy's rewrite is invalid. Use the compiling original geometry in the current tree
as the starting source. Keep the old copy unchanged for comparison.

### M28 — Safe geometry decomposition

**Difficulty** — Very hard. An invalid prior rewrite, numeric parity and geometry consumers across packages.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M28 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Safely decompose the compiling geometry sources, preserve missing live declarations and numeric behavior, and update all affected check source lists. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Restore/retain every live declaration, including projection, rays, view angles, interaction patches
and normalize4. Preserve applyProjection, the original NaN/minimum-radius guard, float/double
accumulation and coordinate-space semantics. Split MonitorMesh by mesh, ray hit, ViewProjection,
interaction patches and view helpers. Consolidate math only with demonstrated identical results.
Keep check-only declarations and update all harness lists. Compare numerical outputs with baseline
and run `monitor_warp`, `dynamic_projection`, `curved_resize`, `focus_interaction`, `surface_input`,
`gestures`, `resize_beam`, and diagnostics geometry. Document units and spaces.

### M29 — Native journal and warp

**Difficulty** — Very hard. Native mesh submission and lifecycle ordering on known crash routes.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M29 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Close confirmed native journal gaps and split MonitorWarp without changing native operation order, pacing, lifecycle or presented geometry. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Close confirmed missing journal lines immediately before existing native calls in curved input,
GrabGuideRenderer, FrozenMonitor and MonitorWarp. Keep disposal/retirement rules. Split MonitorWarp
output selection, curved creation, shape submission, cutouts, input listener and publication by
moving whole blocks. Clean redundant conditions only with identical short circuit and smart cast
behavior. Keep native mesh gating, settle/pacing intervals and all frame boundaries.
Run `native_journal`, `native_updates`, `native_surface_lifecycle`, `monitor_warp`,
`curved_resize`, `surface_input`, wiring and Android verification.

### M30 — Desktop scene and manipulation

**Difficulty** — Very hard. Scene composition, input geometry and manipulation state are tightly coupled.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M30 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Split DesktopScene and shorten manipulation helpers while preserving Compose state, submitted geometry, frame order and native lifetime rules. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Split DesktopScene's large composables/effects by moving cohesive blocks. Preserve remembered
state, keys, composition order and submitted geometry. Shorten GrabGuideRenderer and
GrabInteraction while keeping GrabTracking independent of Compose and SubmittedSurfaces; retain
TwoHandState recomposition semantics. Search for qualityReferences before removal and retain
check-only MonitorSystemControls. Finish desktop/surface/manipulation documentation and explicit
imports. Run all geometry, focus, frozen frame, native, gesture and resize checks plus full suite.
Review every native call and report the headset checks still required.

## M31 — Final integrated verification

**Difficulty** — Hard. Repository-wide integration, compatibility review and verification evidence.

**Copy-ready prompt**

```text
Implement Floatdesk refactoring module M31 only. Read /home/eh930/project/apps/floatdesk/.handoff/IMPLEMENTATION_PLAN.md, AGENTS.md and the progress ledger before editing. Complete the final integrated verification and report, reviewing all module evidence, checking documentation and recording any remaining headset-only observations. Follow the module completion gate, update the progress ledger and record the exact next step if interrupted.
```

Confirm every module's acceptance evidence and progress status. Re-read the entire accumulated diff
including initially untracked package moves, format and docs. Ensure the baseline behavior contract,
current open issues and all report-only items remain accounted for. Verify no Cerberus worktrees or
live service artifacts were overwritten.

Run default `python3 scripts/verify.py`, Android group with normal Gradle cache, Java smoke javac
and reflection checks, and integration group in a separate copy outside the sandbox. Run applicable
manual private X11 and static-stream checks recorded in M00. Check documentation links and current
paths. Record exact logs and outcomes, including any blocked checks or baseline failures. Retain
pending headset observations for composition, depth, hit areas, input, native lifetime, thermal and
wake. Do not force wearer testing or declare a crash fixed from build results.

Write the final report requested in the original handoff covering architecture, structural changes,
bugs and tests, compatibility decisions, documentation, outstanding debt and intentional changes.
Do not commit or deploy without owner authorization.
