# Refactoring of Floatdesk: final report

29 December 2026. Covers modules M01 to M31 of the [plan](IMPLEMENTATION_PLAN.md). Details and log paths of each
module are in the [progress ledger](PROGRESS.md).

## Result

All modules are integrated, and all automated checks pass. Nothing has been tried on the headset, installed or
deployed. The live host still runs its build of 24 December.

The work is in local commits on `correction/wip-merge-reviewed-72ace75`, one for each module from M05 on, plus one for
a late fix. M01 to M04 are in the first commit, `1fd20eb`, together with the package moves and documentation that came
before them. Nothing is pushed.

## Structure

The package boundaries and the direction of dependencies are as the
[architecture guide](../docs/architecture.md) describes them. The large files are now divided by task:

| Before | Lines | Now |
| --- | --- | --- |
| `windows.rs` (host) | 3,047 | Catalogue, shell, grouping, companions, bounds, occluders, actions, KWin |
| `WorkspaceRuntime.kt` | 2,109 | 236 lines, plus state, effects, palm actions, panes and the steps of a frame |
| `WindowMagnifierPanel.kt` | 1,659 | The steps of one run of a pane |
| `session.rs` (host) | 1,547 | Control loop, shared state, packets, messages, display changes, streaming |
| `DeskConnection.kt` | 1,424 | 1,015 lines, plus requests, telemetry, cursor map, video sockets |
| `monitor_pool.rs` (host) | 1,346 | Outputs, arrangement, Plasma, changes, status, saved layout |
| `VideoCompositor.kt` | 1,323 | 508 lines, plus EGL session, drawing passes, window layer |
| `capture.rs` (host) | 1,279 | Capture, shared memory, scaling, atlas, window capture |
| `control.rs` (protocol) | 1,232 | Packet types, decoding, cursor fragments |
| `DesktopScene.kt` | 1,211 | Scene, one desktop, frame loop, input policy, canvas ticket, cutouts |

## Bugs fixed

Each has a regression check, except where noted.

**Stored data**

- A damaged row in the workspace file could lose the whole workspace. Now only that row falls back to a default, and an
  unreadable file is archived before anything overwrites it.
- "Disable virtual screens" followed by Restore did not work if one of the screens was rotated (M27).
- If disabling failed halfway, a second attempt forgot the screens that were already off (M31).
- A refused change of the screen size deleted the only record of the original size (M24).

**Video and connection**

- An encoder that failed while running stalled the desktop stream for good (M20).
- A client that returned after a goodbye did not get a keyframe at once (M21).
- A decoder that failed to start or stop was not released (M12). The same held for a compositor (M13).
- After a quick reconnect two control loops could run at once (M14).
- A new window size blocked the main thread of the client for up to several seconds (M15).
- A window stream that panicked kept one of the eight places for good (M22).
- Capture needed the DAMAGE extension, although it has a fallback (M24).

**Panes, windows and input**

- Leaving the palm editor did not always unblock input (M02). A failed coordinate conversion could end the gesture loop
  or leave input held (M03).
- A flat pane alternated between two sizes while it was resized (M06).
- A shell slot that switched windows kept the hover and drag state of the old window (M07).
- A window that had just closed could hide the dropdown of another window (M25).
- An edge of the grab outline that shrank to nothing never came back (M29).

**Checks**

- Four headset smoke tests did not compile, and one looked up a method with old parameters. They are now compiled with
  every Android verification (M16).
- Two host checks and the decoder check failed at random under load: `check-gaze-focus`, `check-static-stream` and
  `decoder_recovery`. All three were faults of the checks, not of the product.

The suspected freeze when only a part of the desktop is captured does not exist. A test now covers it (M26).

## Compatibility and intentional changes

- Protocol, saved keys, gesture thresholds and timings are unchanged. All constants of client and host were compared
  with the baseline for the final review.
- New in saved files: the rotation of a virtual screen. Older hosts ignore it, and files without it still load.
- An empty `XDG_STATE_HOME` now means the default directory.
- Removed because nothing used it: H.265 branches in the encoder, and the client's memory field.
- Left as they are, by decision: companion depth scale, shell slots by list position, keyframe requests from any
  peer, reply history across reconnects, and the 2 s lease of the cursor map.

## Documentation

The architecture guide describes the present files, with new sections on the runtime, panes and the desktop. Comments state purpose, units, coordinate spaces, threads and the meaning of null for the main types and
functions. Small helpers with clear names have none.

## Verification

On the final source:

| Check | Result |
| --- | --- |
| Rust, Python and wiring | 6 of 6 |
| JVM checks | 39 of 39 |
| Android build, lint, format and smoke compilation | 3 of 3 |
| Integration group, in a separate copy | 8 of 8 |
| X11 tests on private displays | 17 of 17 |
| `check-mouse-x11`, `check-static-stream` | Passed |
| Links and paths in the documentation | No broken ones |

For the risky splits, old and new code also ran side by side on random input and gave the same results: packet decoding,
curved geometry, native calls of the desktop, grab guides, two-hand grab and the frame loop. For the last two, small
errors were inserted on purpose, and the comparison found each of them.

The host has 124 unit tests, up from 95. There are eight new client checks and one new host check.

## To confirm on the headset

In ordinary use, without forced tests:

1. Popups and the preview while dragging: depth, and resizing a flat pane.
2. A shell slot that changes its window while you point at it.
3. Palm menu, palm editor, panes, Follow, and wake.
4. Resizing a window without a freeze, and disconnecting and reconnecting with an immediate picture.
5. Switching between flat and curved, hover, drag, corner resize, and the frozen picture during a grab.
6. Two-hand guides, the layout marker, and opening and closing Settings.

Not run, because they need the live desktop or a device: the headset smoke tests, moving and restoring a real screen,
the touchpad test, and the benchmarks.

## Outstanding

- The native crashes and wake failures in [open issues](../docs/open-issues.md) are not addressed, and no build result
  says anything about them. The journal now covers more of the native calls that come before a crash.
- Open issues has a new list of ten suspicions from reading the code. The first to look at is that children of shell
  panels probably never appear, because their owner is looked up under a different key.
- `DeskConnection.kt`, `MonitorWarp.kt` and `MonitorMesh.kt` are still 750 to 1,000 lines. Each has one task, and
  dividing them further would spread shared state over more files.
- `AGENTS.md` still tells agents to continue this refactor.

## Post-refactor review and live test

The release review corrected shell companion submission lookup, focus gating during an
edit with an absent palm panel, and desktop decoder input starvation. Targeted JVM
regressions and Android verification passed. The host artifact matches the integrated
host inputs used for the successful M31b integration verification.

On 29 December the host was restarted with that release binary and the updated debug APK
was installed and launched on the Galaxy XR. Startup logs show host connection, tracking
reacquisition and continuing decoded video frames. The wearer subsequently confirmed that the headset is working as before. The additional full verification rerun was still running at deployment.
The [progress ledger](PROGRESS.md) records the deployment hashes, logs and rollback location.
