# Open issues

Everything that is known to be broken, unverified or deliberately postponed. Remove an entry when it is resolved, and
record a new crash in [crash routes](xr-crash-routes.md). The evidence behind older entries is in
[history](history/README.md).

The wearer has asked that intermittent problems are left to ordinary-use logging. Do not ask for forced wakes, outages
or repeated stress runs.

## Crashes and wake

| Issue | What is known | Next step |
| --- | --- | --- |
| X server crash that logs the wearer out | An upstream bug in the modesetting driver before X.Org 26.1 (fixed by `e19e86c2`): after an XTest click it can read a freed cursor at the next warp. The host now uses a virtual mouse for all moves and buttons and no longer triggers it. In a virtual machine with the faulty driver 600 drags and clicks passed, in a state where one warp crashed the server in 3 of 3 runs. Other programs that click through XTest, such as `xdotool`, can still trigger it, and so can their warps after an earlier XTest click in the same login. Evidence is in the [crash history](history/crash-incidents-2026.md). | Watch ordinary use of Hand Mouse. If it happens again, the patched driver packages in `.agent-artifacts/xorg-cursor-crash/` fix the driver itself. |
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
- The virtual mouse of the host: the touchpad gestures beside it. Clicks, right clicks, drags and the physical mouse
  across objects work.
- Double and triple clicks with the rest after a click: whether they are reliable, whether the pointer feels stuck after a
  single click, and whether a quick second click close by still hits its own target.
- The gaze check of Aim to magnify and the menu marks: whether a mark still appears whenever it is wanted. Refusals are in
  the `gaze check` lines with `use=aim`.
- Hand Mouse on the native ray: drags along and past an edge, on the flat and curved desktop and in magnifiers, and
  whether the cursor still jumps at the release.
- Corner resizing while reclining, now that its ray is converted correctly.
- Panel popups that appear only after they have settled: whether the delay is noticeable, and whether the unknown-material
  aborts around the clock's calendar become rarer.
- Zoom with index pinch too: whether the size drifts too much during a pan, and whether the release jumps on a curve.
- The gaze check of the palm menu: that a palm held low still opens it. Refusals are in the `gaze check` lines with a
  `PALM_` contact.
- Gesture-loop recovery: confirm in ordinary use that a tracking-coordinate failure or missing root ends held input and
  subsequent valid frames resume interaction. JVM checks exercise conversion failure, cancellation and release dispatch.
- Palm editor: entering and leaving Edit with the palm turned away, preserving the draft through ordinary resume, and
  keeping focus blocked while the edited panel is absent.
- Child windows of shell panels: confirm that they appear once the parent has presented.
- Streaming over the USB cable: start without Wi-Fi, plug in and unplug during a session, magnifiers over the cable, and
  sleep and wake with the cable attached. The relays, the discovery rules and adb were tested separately, the last two
  steps also over the real cable, but not the whole app.
- Desktop sound: audible quality, its delay against the picture, and wake. The decoder and the player ran on the headset
  with a test signal and with silence.
- Everything the December 2026 restructuring touched in composition, depth, hit areas, native lifetime and wake. It was
  verified by builds and JVM checks only.

## Input

| Issue | What is known |
| --- | --- |
| Quick and repeated pinches are missed | Intermittent for index and middle, on both hands. The recognizer handles every contact it is given in the checks. The pinch trace separates contacts the SDK never reported from ones that were filtered. Do not tune thresholds before a trace shows which it is. |
| Ring pinch for pan and zoom | Under evaluation, measured on 30 December 2026. Right hand: ten ring pinches came as close as 16 to 20 mm, and one of them only to 30 mm. The middle finger stayed at least 79 mm away. Left hand: nine ring pinches came as close as 20 to 25.5 mm, with the middle finger at least 56 mm away, so it needs a looser distance. In middle pinches of both hands the ring finger stayed at least 34 mm away, and in about 13 minutes of recorded use it never came closer than 28 mm outside the test. |
| Two-hand acquisition | Native events, hover contacts and joint samples arrive separately. Moving acquisition onto submitted geometry needs a contact and a geometry snapshot from the same native frame. An earlier attempt without that was reverted. |
| Beam distortion on tall magnifiers | Seen in the part of a tall magnifier that shorter content used before. Suspected in the retained canvas. |
| Duplicated hands | The system sometimes reports two skeletons for one hand, also outside Floatdesk. The app keeps the established owner. |
| Hand rays in mixed eye and hand aiming | The SDK has no app-level override. Hand-only aiming in the system settings works. |

## Windows and cursor

- Nested menus are slightly misaligned. Their placement does not use the 2D map, so the new map does not settle it.
- With partly overlapping dialogs, a click on the visible part of a lower one is not confirmed on the headset. Low
  priority.
- The cursor glow and the routing to supporting objects sometimes disappear after wake until Hand Mouse aims at one.
- An idle screen sometimes keeps old content until something new is drawn on it.
- Video packets sometimes stop for minutes while Wi-Fi stays connected. Receive timeouts are logged with the age of each
  stage.
- With two network interfaces on one subnet, the host may reply from the address that the client did not contact. The
  client rejects those replies and shows a connection warning although video continues.
- On a curved desktop a pan can jump briefly when a new curve replaces the present one, on release or after
  about 57° of one long pan. The likely cause is that pose and mesh reach the compositor separately. The wearer finds it
  acceptable.

## Sound and USB

| Limit | What is known |
| --- | --- |
| Speakers keep playing | The host records the default output and does not mute it. Muting it in software also silences the recording. Whether a hardware mute does depends on the sound card. A separate output for the headset would solve it. |
| Sound may trail the picture | About 80 ms are buffered on the headset, and nothing aligns sound with video frames. |
| USB needs debugging | The cable works only with USB debugging allowed and an adb server running on the computer. Restarting that server moves the session to Wi-Fi for a few seconds. |
| USB tethering is not preferred | A tethered network is found like any other, but treated like Wi-Fi. |

## Suspected from reading the code

Found during the December 2026 restructuring and left unchanged. None has been seen to cause a problem.

| Where | Suspicion |
| --- | --- |
| Shell slots | They are assigned by list position, so adding or removing a panel can replace several canvases at once. A known crash risk. |
| Companion depth | The depth scale is always 1. A reused child canvas may sit at the wrong depth. Needs a look on the headset. |
| Desktop decoder shutdown | `MonitorDecoder.stop()` waits only 500 ms for each thread. Codec shutdown itself may take longer. |
| Main thread of the client | `windowDestination` can wait 5 s, and the first capture waits for its compositor. |
| Disconnecting | The last, empty cursor map is probably dropped because the epoch has already changed. |
| Typing observer | Its thread ends on a connection error while `start()` has already returned true. It negotiates XInput 2.0. With 2.2 it could also see keys typed into a screen locker. |
| Window catalogue | One failed read publishes an empty list. |
| `window_action` | Can block the control thread for several `gdbus` calls of up to 1 s each. |
| Virtual screens | Resizing a virtual screen that this host did not add makes the host its owner, so it is switched off at exit. |

## Known gaps in the code

- `store.viewerReference` is still set to the live head pose on every tracked frame. Nothing should be placed from it.
- Layout edit previews, the first native request of a surface and direct decoding still use authored geometry, because no
  submitted geometry exists at that point.

## Not planned

Encryption, other platforms and WebRTC transport are possible extensions. The host's backend traits are the place for
them. Custom gesture mappings and wink activation were discussed and never started.
