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
| Unknown-material abort | The renderer in the system rejects a change that uses a material it does not know, and stops. The app aborts [soon after](xr-crash-routes.md#aborts-that-report-an-older-failure). It follows surfaces with a new touch layer, in use and [at the start](xr-crash-routes.md#when-the-renderer-rejects), where about one start in eight was rejected. The likely cause is that touch layers were [copies of one loaded model](xr-crash-routes.md#copies-of-a-loaded-model). Each now has its own, and 24 starts in a row passed, and an outline of the grab guides is one instance of a model with all its parts. The app holds shapes back after a rejection, but reusing a surface still aborts. | Watch for `op=rejected` in ordinary use, and after the first outline of a two-hand grab. The drag preview and detached dialogs still create surfaces in use. A restart right after a rejection stays the last resort. |
| Drag previews replace their surface | The preview of a dragged window retires its canvas and creates another for every new size: 38 of 104 video surfaces on 31 December. | If the popup sheets look right on the headset, give the preview one kept canvas as well. |
| Desktop patch missing while the reference is sharp | Cause found on 1 January 2027: the desktop was still drawn at 3456 by 2160 after 5120 by 3200 had been requested, because Android XR [loses such requests](architecture.md#the-desktop-is-resized-without-a-producer). The desktop is now released before each request, and a lost one is repeated. | Remove this entry when the patch no longer goes missing in ordinary use. Lines with `desktop output size … after … repeats` show requests that were still lost. |
| Missing renderable after full standby | Aborts 40 to 600 ms after the scene becomes ready, before the app creates anything. | Find which retained entity is stale. |
| Crashes during window focus without magnifiers | The wearer reported many. The one that was captured, PID 28975, has the signature of the full command queue, and changes of focus submit many shapes. That cause is [fixed](history/crash-incidents-2026.md). | Compare each new report before assigning it. |
| Retired native surfaces | They are unparented and never disposed, so they accumulate: 283 in one hour of heavy use. Disposing at once crashed. | Choose a reuse pool or a delayed release from soak data. |

## Waiting for a headset check

- Two-hand resizing of a magnifier: matching preview, collider and released size, and no edge freezes.
- Entering Layout after its guides were serialized.
- An enlarged desktop size surviving Done and re-entering Layout, and Focus followed by Reset returning to it.
- The first Reset support press sizing a vertical panel correctly.
- The fist: that it starts Follow right after a start, a wake and a reset, holds while the head turns, and is not refused
  when it should count. The `follow fist` lines give the reason, and the `gaze check` lines with a `FIST_` contact the angle.
  Hands off ending it, and rearming afterwards.
- The layout after a start and a wake: that it stays in its place in the room after a short break, ends up straight ahead
  otherwise, and how going along until the head rests feels. The `seat_origin` line names the rule in `place=` (`ROOM`,
  `FRONT` or `VIEW`) and gives the origin in the room before and after. `seat_settled` gives the place at the end.
- One hour of soak samples with active rendering.
- The step with fewer pictures shortly before a cooling pause: that it comes before the pause, and how often.
- The virtual mouse of the host: the touchpad gestures beside it. Clicks, right clicks, drags and the physical mouse
  across objects work.
- Double and triple clicks with a rest of 0.4 s after a click, now without a limit on the movement of the hand.
- Hand Mouse on the native ray: drags along and past an edge, on the flat and curved desktop and in magnifiers, and
  whether the cursor still jumps at the release.
- Corner resizing while reclining, now that its ray is converted correctly.
- Popup sheets on the curved desktop: no old picture when one menu follows another, aiming at what lies between and beside
  the menus, and how noticeable the moment is in which a menu beyond the edge of a window turns sharp. Place, sharpness
  and the mouse were confirmed on 1 January 2027, for small and large windows.
- A new magnifier below the one whose button was pressed, for one that is turned or near the edge of the view.
- Adding, removing and adding a magnifier again: its place, size and sharpness, and that the others do not blink. Four
  magnifiers pinned to different windows, with a dialog open.
- Menus of a magnifier with the head beside the saved seat. They are much nearer than their window and placed for the
  seat, so they may seem to slide against the window.
- The first menu after a start and after a long pause, and a second panel popup while one is open.
- Panel popups that appear only after 0.2 seconds: whether the delay is noticeable.
- No gray scene after a build was installed while the headset slept.
- Sharpness of the window patch on the desktop and of magnifiers, now that windows are no longer scaled: with small and
  full-screen windows, on the flat and curved desktop, and whether thin lines flicker while the head moves. A magnifier's
  canvas now uses up to 26 MB per buffer instead of 8.
- Index finger set to drag and zoom: whether the size drifts too much during a pan, and whether the release jumps on a curve.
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
| Two-hand acquisition | Native events, hover contacts and joint samples arrive separately. Moving acquisition onto submitted geometry needs a contact and a geometry snapshot from the same native frame. An earlier attempt without that was reverted. |
| Beam distortion on tall magnifiers | Seen in the part of a tall magnifier that shorter content used before. Suspected in the retained canvas. |
| Duplicated hands | The system sometimes reports two skeletons for one hand, also outside Floatdesk. The app keeps the established owner. |
| Hand rays in mixed eye and hand aiming | The SDK has no app-level override. Hand-only aiming in the system settings works. |

## Windows and cursor

- Nested menus of applications are slightly misaligned. Their placement does not use the 2D map, so the new map does not
  settle it.
- With partly overlapping dialogs, a click on the visible part of a lower one is not confirmed on the headset. Low
  priority.
- The cursor glow and the routing to supporting objects sometimes disappear after wake until Hand Mouse aims at one. One
  cause is fixed: a magnifier left the mouse map while its stream paused. Whether wake had another one is not known.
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
| Companion depth | For companions with a pane of their own the depth scale is always 1. A reused child canvas may sit at the wrong depth, as the popup sheets did until they were scaled. Needs a look on the headset. |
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
