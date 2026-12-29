# Open issues

Everything that is known to be broken, unverified or deliberately postponed. Remove an entry when it is resolved, and
record a new crash in [crash routes](xr-crash-routes.md). The evidence behind older entries is in
[history](history/README.md).

The wearer has asked that intermittent problems are left to ordinary-use logging. Do not ask for forced wakes, outages
or repeated stress runs.

## Crashes and wake

| Issue | What is known | Next step |
| --- | --- | --- |
| Unknown-material abort | SplitEngine aborts 50 to 500 ms after curved surfaces are created or change, also when allocations are serialized. The material ID cannot be mapped to a surface. | Keep the transaction scheduler and the journal. Fix a route when a trace ties it to one owner. |
| Command-stream overflow | Filament runs out of command buffer around surface and collider creation and during long desktop resizes with repeated curved meshes. | Same. Do not change pacing or buffer size without a trace that isolates the cause. |
| Missing renderable after full standby | Aborts 40 to 600 ms after the scene becomes ready, before the app creates anything. | Find which retained entity is stale. |
| Gray screen after wake | The activity resumes but Android XR withholds the spatial capabilities. Restarting the task recovers it. A duplicate task was present once. | Decide on one bounded automatic task restart. It must not be able to loop. |
| Crashes during window focus without magnifiers | The wearer reports many crashes. PID 28975 had a custom-mesh setter SIGSEGV after repeated focus-changed desktop shape submissions and no magnifier pane key; that is a matching lead, not proof that all reported crashes share this cause. | Preserve ordinary-use captures and compare each new fatal report before assigning it to this route. |
| Retired native surfaces | They are unparented and never disposed, so they accumulate: 283 in one hour of heavy use. Disposing at once crashed. | Choose a reuse pool or a delayed release from soak data. |

## Waiting for a headset check

- Two-hand resizing of a magnifier: matching preview, collider and released size, and no edge freezes.
- Two-hand guide creation through the shared transaction gate, on the desktop and on supporting objects.
- Entering Layout after its guides were serialized.
- An enlarged desktop size surviving Done and re-entering Layout, and Focus followed by Reset returning to it.
- The first Reset support press sizing a vertical panel correctly.
- Hands off ending a fist-driven Follow, and rearming afterwards.
- One hour of soak samples with active rendering.
- Gesture-loop recovery: confirm in ordinary use that a tracking-coordinate failure or missing root ends held input and
  subsequent valid frames resume interaction. JVM checks exercise conversion failure, cancellation and release dispatch.
- Palm editor: entering and leaving Edit with the palm turned away, and preserving the draft through ordinary resume.
- Everything the December 2026 restructuring touched in composition, depth, hit areas, native lifetime and wake. It was
  verified by builds and JVM checks only.

## Input

| Issue | What is known |
| --- | --- |
| Quick and repeated pinches are missed | Intermittent for index and middle, on both hands. The recognizer handles every contact it is given in the checks. The pinch trace separates contacts the SDK never reported from ones that were filtered. Do not tune thresholds before a trace shows which it is. |
| Cursor jump after a Hand Mouse drag | The held path follows the wrist and hover follows the system's aim, so they can disagree at release. The handoff is bounded but can still be visible. |
| Two-hand acquisition | Native events, hover contacts and joint samples arrive separately. Moving acquisition onto submitted geometry needs a contact and a geometry snapshot from the same native frame. An earlier attempt without that was reverted. |
| Beam distortion on tall magnifiers | Seen in the part of a tall magnifier that shorter content used before. Suspected in the retained canvas. |
| Duplicated hands | The system sometimes reports two skeletons for one hand, also outside Floatdesk. The app keeps the established owner. |
| Hand rays in mixed eye and hand aiming | The SDK has no app-level override. Hand-only aiming in the system settings works. |

## Windows and cursor

- Overlap marks on the 2D map can appear between objects that do not overlap, because outlines are reduced to rectangles.
  The proposed fix is an origin-aligned spherical map with polygon outlines. See the December 2026 architect handoff in
  the history.
- Nested menus are slightly misaligned. Postponed to the same change.
- With partly overlapping dialogs, a click on the visible part of a lower one is not confirmed on the headset. Low
  priority.
- The cursor glow and the routing to supporting objects sometimes disappear after wake until Hand Mouse aims at one.
- An idle screen sometimes keeps old content until something new is drawn on it.
- Video packets sometimes stop for minutes while Wi-Fi stays connected. Receive timeouts are logged with the age of each
  stage.
- With two network interfaces on one subnet, the host may reply from the address that the client did not contact. The
  client rejects those replies and shows a connection warning although video continues.

## Suspected from reading the code

Found during the December 2026 restructuring and left unchanged. None has been seen to cause a problem.

| Where | Suspicion |
| --- | --- |
| Children of shell panels | `WorkspaceCompanionPanes` looks up the owner of a shell window under a `system:` key, but shell panels are submitted under `shell:`. A child that is not a shell window itself would not appear. Needs a look on the headset. |
| Shell slots | They are assigned by list position, so adding or removing a panel can replace several canvases at once. A known crash risk. |
| Companion depth | The depth scale is always 1. A reused child canvas may sit at the wrong depth. Needs a look on the headset. |
| Desktop and window decoders | `queue()` repeats without a limit while a codec accepts no input and does not throw. `MonitorDecoder.stop()` waits only 500 ms for each thread. |
| Main thread of the client | `windowDestination` can wait 5 s, and the first capture waits for its compositor. |
| Disconnecting | The last, empty cursor map is probably dropped because the epoch has already changed. |
| Typing observer | Its thread ends on a connection error while `start()` has already returned true. It negotiates XInput 2.0. With 2.2 it could also see keys typed into a screen locker. |
| Window catalogue | One failed read publishes an empty list. |
| `window_action` | Can block the control thread for several `gdbus` calls of up to 1 s each. |
| Virtual screens | Resizing a virtual screen that this host did not add makes the host its owner, so it is switched off at exit. |

## Known gaps in the code

- During a palm edit, the pause path in `WorkspaceFrameLoop.kt` and the missing scene-root path in
  `WorkspaceFrameTracking.kt` clear the live palm panel.
  The edit session and draft remain, and Hand Mouse and window drag are blocked. Focus taps can be unblocked until
  the live panel is reacquired, because `WorkspaceInputGate.focusReasons` checks the live panel.
- `store.viewerReference` is still set to the live head pose on every tracked frame. Nothing should be placed from it.
- Layout edit previews, the first native request of a surface and direct decoding still use authored geometry, because no
  submitted geometry exists at that point.

## Not planned

Encryption, other platforms and WebRTC transport are possible extensions. The host's backend traits are the place for
them. Custom gesture mappings and wink activation were discussed and never started.
