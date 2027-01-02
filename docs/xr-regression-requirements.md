# Behavior requirements

This is the behavior contract for Floatdesk: what the wearer has asked for and accepted. Code changes must keep it
true. When the wearer changes a decision, edit the statement here instead of adding a dated note below it. What is
known to be unmet or unverified is in [open issues](open-issues.md), and how the code meets these requirements is in
the [architecture guide](architecture.md).

- [Orientation independence](#orientation-independence)
- [Desktop and projection](#desktop-and-projection)
- [Depth order and cutouts](#depth-order-and-cutouts)
- [Placement and the origin](#placement-and-the-origin)
- [Layout mode](#layout-mode)
- [Hand input](#hand-input)
- [Focus and window dragging](#focus-and-window-dragging)
- [Palm menu, toolbars and settings](#palm-menu-toolbars-and-settings)
- [Mouse cursor](#mouse-cursor)
- [Magnifiers](#magnifiers)
- [Companion windows](#companion-windows)
- [Panels and shell popups](#panels-and-shell-popups)
- [Streaming and recovery](#streaming-and-recovery)
- [Host displays](#host-displays)

## Orientation independence

The wearer may sit, recline, lie on their back or side, and may change position between sessions.

- Never use gravity, the world's vertical axis or the tracking space's axes as a reference for placement, alignment or
  orientation. "Horizontal", "vertical", "up" and "level" mean the origin frame's axes, or the head's axes for
  head-relative UI.
- A session that ends sitting up and starts lying down shows every object in front of the wearer, in the same
  arrangement relative to the head.

## Desktop and projection

- The desktop stays visible after startup, Reset, resize, mode switches, reconnection, closing Workspace, and headset or
  host sleep. It starts with the view centered.
- Corrupt saved transforms are repaired without deleting valid settings or other placements. Invalid geometry is
  rejected before it reaches native code.
- Spherical projection applies to every element that follows the flat/curved setting, with the same mapping at startup
  and after a mode switch. In curved mode the viewer is at the sphere's center, angular spacing is uniform, and the part
  in front of the head looks locally straight. Head orientation steers the curvature.
- Orientation, aspect ratio, image coverage, sharpness, and the match between visible and interactive bounds survive
  switching in both directions, also on very large desktops.
- One combined desktop follows the host's multi-monitor arrangement. Desktop gaps never show stale pixels. The visual
  spacing between screens is a separate, possibly fractional setting and does not change which screens are adjacent.

## Depth order and cutouts

- From farthest to nearest: desktop, magnifiers, panels and shell menus, diagnostics. Enlarging the desktop never buries
  a foreground object. Input priority follows visibility.
- Transient popups are moved in front of whatever they must cover, keeping their direction and apparent size. The fit
  uses submitted geometry and clears both the triangle chords of the visible aperture and the owner's full retained
  canvas.
- Fixed objects keep their authored radial depth from the origin seat, even when the desktop overlaps them.
- Depth sorting of separately composited video does not work on this platform. The desktop mesh is cut open under
  foreground panes instead. Only a pane that has presented opaque content may cut a hole. Pending captures, beams and
  other decoration never do. If a mask cannot be applied safely, the original video stays.
- Stale cutouts disappear on hide, Reset, resize and mode change. The surrounding desktop pixels and the gaps between
  screens stay correct.
- Hand beams and layout axes are real geometry that never intercepts input, visible over live video, and even in color
  and brightness across screen edges. The left hand is cyan and the right hand violet.

## Placement and the origin

- Every object, including the desktop, has a position, orientation and size relative to the workspace origin. Outside
  layout mode nothing changes them: not restarts, wakes, tracking loss, low light, focus or loading a saved layout.
- Depth is a fraction of the viewing-distance range, spaced in diopters. Lateral position and size are divided by the
  object's layer distance from the eye. Changing the nearest or farthest distance redistributes objects over the new
  range and keeps their direction and apparent size. The palm menu stays at 0.40 m.
- On cold start and on every wake, the layout is where it was in the room, if the wearer was away for at most five minutes,
  is still in the seat (within 0.4 m) and has the layout in front (within 45°). Closing and opening the app with the head
  still moves nothing, also after Follow had placed the layout.
- Otherwise a start or a wake puts the layout straight ahead and level, exactly where **Reset desktop** would. It then goes
  along with the head until the head has rested for half a second, for 2.5 seconds at most, or until a hand pinches.
- After a sudden tracking discontinuity during use, and whenever the system moves its origin, the layout keeps its position
  relative to the last reliable head pose. All of these use the head's full orientation, roll included.
- A turn of the head during a pause of the app itself never turns the layout.
- **Reset desktop** moves the seat to the wearer and rotates the whole arrangement about that point until the origin is
  straight ahead and level. Authored sizes, radial distances and the arrangement are preserved, and temporary focus is cleared.
- **Reset support objects** places every supporting object around the unmoved desktop, hidden ones included. It uses the
  saved seat, so head position makes no difference:
  - The magnifier goes below the desktop, the desktop reference to the left, and each panel on the edge it occupies on
    its output.
  - A magnifier or the reference takes the desktop's apparent size, fitted by aspect ratio. A vertical panel takes its
    apparent height, a horizontal panel its apparent width. Flat objects compare subtended angles, and curved ones arc
    over radius.
  - Visible magnifiers use the aspect ratio of the capture they show. Hidden ones use their saved aspect ratio.
  - A panel sits nearest the desktop on its side and other objects stack outward against it, each touching its inner
    neighbor. Panels of disconnected outputs leave no gaps.
- Focus framing is temporary. It is never saved in the workspace, the history or a layout slot.

## Layout mode

- One hand moves an object by angle. A second hand on the same object takes over as free two-hand manipulation without a
  jump. There are no separate switches for the two.
- One-hand movement stays on the object's radial layer around the seat, faces the object toward the origin's viewer, and
  follows only the part of the hand's motion that crosses the line of sight. Pulling the hand toward the body can never
  carry an object, or the origin, through or behind the viewer.
- Two-hand movement may change direction, orientation and size. It never changes the object's radial depth. Only the
  viewing-distance setting does that.
- A two-hand grab needs two valid, separated contacts on the same object. The separation is an angle and does not grow
  with the desktop. If the first pair sample is invalid it is retried while both pinches stay held.
- During a two-hand grab, both contacts, their tethers and an in-hand wireframe are shown and the single aiming beam is
  hidden. A usable beam stays visible until the two-hand guides are ready.
- The preview survives short gaps in the pinch samples. Release commits exactly the pose and size last shown.
- Dragging the origin turns its frame along the viewer-centered sphere. The frame faces the saved seat and stays upright by
  the seat's axes, so repeated drags add no roll. The seat and every object, hidden ones included, keep their place in the
  world. Moving the desktop moves only the desktop.
- **Reset origin** puts the origin at the desktop's center and levels its frame the same way. No object moves.
- Origin spheres keep a constant apparent size and stay grabbable. The axes pass through them without stealing aim. Near
  guides are cyan and far guides violet.
- Corner handles of the desktop and of the panes sit in front of the submitted corners, keep a constant apparent size,
  and work in flat and curved mode. They are hidden while a two-hand grab holds the object. Resizing previews on the
  existing canvas and commits once on release.
- **Align**, **Snap**, **Face** and **Auto adjust** use the origin's axes. Snap packs the
  presented images in the same 2D map that the mouse uses, seen from the saved seat, wherever the wearer's head is now. It
  works outward from the desktop with the smallest movement, removes gaps and overlaps, and keeps each object's distance. Auto first returns an object that is behind the viewer, or more than about 80°
  off the line of sight from the saved seat, to its default side.
- Undo, Redo and saved slots clear temporary focus first. A slot restores the arrangement around the current origin.
  Undoing an origin edit never displaces the layout.
- Entering Layout clears temporary focus. Layout mode suspends focus, window dragging and their menus. The 2D map is
  shown.

## Hand input

### Pinches

- Desktop, panels and magnifiers share the pinch settings and the same transitions. A pinch opens at the same distance
  at which it closes. A quick contact is a click and needs no dwell.
- Thumb and index: click on release, repeat for multiple clicks, move or hold to drag.
- Thumb and middle: right-click on release, or scroll by moving. Scrolling starts without a fixed wait, is stabilized,
  and is reversed by default with a setting.
- Thumb, index and middle together: middle click.
- Mouse pinches and palm-menu pinches are separate contexts with separate tuning.
- Each gesture rearms when its own fingers open. Opening the whole hand is never required.

| Pinch | Contact distance | Notes |
| --- | --- | --- |
| Index, mouse | 15.5 mm left, 12.5 mm right | A stationary hold of 350 ms starts a drag. Movement starts it at once. |
| Middle, mouse | 15 mm left, 14 mm right | 8 mm of palm movement starts scrolling. |
| Three fingers | the two above | Both contacts within 150 ms. |
| Middle, palm menu | 26 mm, reopens at 35 mm | 60 ms confirmation on the highlighted button. |

Distances are between tracked joints, not skin. Do not change these values as a side effect of other work.

### Hand Mouse

- Hand Mouse is one switch for the desktop and every supporting object except the desktop reference.
- A drag keeps its hand, owner and surface until release, also when hover is lost. The host button is always released on
  cancel, pause and tracking loss.
- A held drag is continuous through acquisition, movement, short tracking gaps and release. Discontinuous samples are
  bounded in the surface's own image coordinates. A sample with an open pinch never advances a drag. After release, hover
  resumes from the last accepted position without a cursor jump.
- The system's own hand ray aims before, during and after a pinch, and the wrist plays no part. The pressed point does
  not move while the fingers close. From then on it moves as the ray moves on the held surface.
- After a left click the pointer rests on the clicked point for 0.4 s, however far the hand moves, so that a second or
  third click hits the same point.
- An index pinch at that point within 0.4 s presses the button as soon as it closes, also if it is then held for longer.
  In its first 0.4 s it never drags, and after that only with a clear movement. The first pinch of a double click still
  clicks when it opens.
- A drag past an edge slides along it, and it comes back as soon as the ray does.
- The beam shows the live contact during a drag and uses the same accepted position as the pointer.
- Hand Mouse must not be able to crash the X server. On a host where clicks would be unsafe they are off, and the hands
  still move the cursor.
- Turning hand aiming off stops hand-driven cursor movement. Hands that are tracked but still keep aiming.
- Two hands reserving an object suppress ordinary clicks and focus.

### Pan and zoom

- Pinches on the desktop itself pan and zoom it. Pinches on the desktop reference, panels, magnifiers and toolbars keep
  their own meaning. Layout mode and Hands off suspend pan and zoom.
- Thumb and ring finger: pan and zoom at the same time, whether Hand Mouse is on or off. The other pinches below work
  only while it is off, because they are mouse buttons otherwise. The ring pinch can be switched off.
- A ring pinch starts only while the index and middle fingers are clearly away from the thumb. Fists, relaxed hands and
  middle pinches bring the ring finger along and must not start one, nor may a fist that opens.
- With Hand Mouse on, a held click, drag or scroll and a held ring pinch exclude each other. The cursor stays in place
  during a ring pinch, and nothing is clicked.
- Thumb and index: move to pan. The image slides through the original desktop frame, as it does with Focus: the desktop
  keeps its orientation and distance, and only which part of the image is in the middle changes. The middle never leaves
  the image. The image follows the hand evenly, so at any zoom one long enough drag reaches every edge. A still index
  pinch does nothing.
- Thumb and middle: pull the hand closer to zoom in and push it away to zoom out, around the held point. The size is
  previewed while the pinch is held, and release keeps the size last shown. The desktop becomes neither smaller than
  authored nor larger than eight times that.
- The desktop does not flicker while a pan or zoom is held. The holes in a curved desktop move with the image for that
  time, and release puts them back under their panes.
- While a pan or zoom is held the beam ends at the held point of the image and moves with it, also when a pane comes in
  between.
- A quick middle or ring pinch without movement returns to the authored view. It also ends a Focus framing.
- All start after 8 mm of palm movement and use the shared contact distances. An open sample never moves the view.
- The index finger can be set to **Drag & zoom**, which is off by default. With it, an index pinch pans and zooms at the same time and without
  thresholds of its own, as a ring pinch always does: movement across the line of sight to the held point pans, and
  movement along it zooms. The middle pinch still only zooms.
- The result is temporary, like Focus. It is never saved, and Reset desktop, Layout and Focus replace it.
- Both speeds and both directions are settings. At normal speed the held point moves twice as far as the hand, and 10 cm
  of hand movement doubles or halves the size.

### Gaze check

- A Hand Mouse, pan or zoom pinch starts only if the hand aims near the gaze. The check only has to stop hands that
  clearly aim outside the view. It is on by default at 25°, and both are settings.
- It is lenient: the better eye counts, a glance within the last 0.3 s counts, and while the eyes are not tracked the
  whole view counts.
- It decides only when a pinch starts. A held click, drag, scroll, pan or zoom never ends because the eyes move away. A
  refused pinch has no effect until it opens.
- While Hand Mouse is on, a hand that aims far from the gaze does not move the cursor. The cursor stays where it is until
  a hand aims near the gaze, and that hand moves it even if the other one moved last. A held click, drag or scroll goes on
  outside. This has the same angle and leniency, and shares its switch with the next point.
- Aim to magnify and the menu marks of windows, magnifiers and the desktop reference respond only to a hand that aims near
  the gaze, with the same angle and leniency and a switch for aiming. A magnified window stays when the eyes move away,
  a mark fades as if the hand had left, and an open menu stays while it is in use.
- The palm menu opens only while the wearer looks near the open palm, with the same angle and leniency and a switch of its
  own. A refused palm opens the menu as soon as the wearer looks at it. The check never closes the menu, and a palm that
  was hidden for less than a second brings it back without a check, because the wearer then looks at the menu.
- A fist starts Follow only while the wearer looks near that fist, with the same angle and leniency and a switch of its own.
  A refused fist starts it as soon as the wearer looks at it. The check never ends Follow.

### Hands off and Follow

- **Hands off** suspends Hand Mouse, pan and zoom, Tap to focus and Drag to move, and keeps their settings.
- Follow can be latched or held with a deliberate fist. A relaxed hand never triggers it. A fist counts once it has been
  closed for 0.2 seconds, also as the first thing that is seen of a hand after a start or a wake. None starts while the
  other hand pinches.
- A held fist goes on through single misread frames, and for 0.4 seconds while its hand cannot be seen. Opening the hand
  ends it.
- Hands off ends a fist-driven Follow at once. So does a reset or a layout edit. A fist that was closed at that moment has to
  open first, and a relaxed hand is open enough. Recovered tracking does not end it. Latched Follow is unaffected.

### Limits

- The app must never claim to override the system's aiming method, tracking or boundary behavior.
- Hovering must never create or remove XInput master devices on the host. Removing a pair crashed the Plasma session.
- Eye Mouse, floating magnifiers and multi-finger air swipes were removed on purpose.

## Focus and window dragging

- On the desktop reference, a stationary index pinch focuses a window and a middle pinch selects a screen.
  **Tap to focus** and **Drag to move** are independent switches, on by default.
- Focus fits the whole selected region inside the central view and inside the authored, unfocused desktop footprint, also
  when focusing repeatedly. It moves the host cursor to the pinch point. It does not start Follow.
- Explicit focus may raise a window. **Gaze to focus** activates without raising, also over a magnifier. It is suppressed
  while typing and for a configurable quiet time, which is shown on the locked window.
- A window drag can start anywhere on the window, also when the window is snapped. The preview starts at the touched
  point, continues across gaps between screens, and stays in front of the reference. If the hand contact drops out, the
  last preview stays.
- A pinch that leaves the tap tolerance cannot trigger focus on release.
- The window is raised once, when movement confirms the drag. Its new geometry is sent only on release.
- During the drag the reference outlines the source and the actual drop target, including the selected snap cell. No
  other window is highlighted. The outlines disappear on release and cancel.
- A window that fits is dropped wholly inside the union of the screens, across adjoining seams if needed. One that is too
  large keeps a reachable part of its top edge on a screen. Preview and release use the same bounded target.
- Snapping uses the work area without the panels.
- The reference's own toolbar resets the desktop size, selects the snap grid, and restores automatic edge snapping.

## Palm menu, toolbars and settings

- The palm menu appears when an open palm deliberately faces the wearer and passes the [gaze check](#gaze-check). The
  other hand can touch it. The same hand's middle pinch presses the button highlighted by gaze, whatever the desktop's
  eye settings are.
- It stays within reach. Labels fit their buttons, successful taps are visible, and Main and Layout are one page each,
  grouped by purpose.
- **Edit** holds the menu open and blocks its normal actions. The item under the first pinch moves and snaps to the
  half-button grid. Labels snap within one row and keep their 11 sp size. Tapping edits a label in place. Losing the
  palm, the tracking or the renderer never loses the draft. Save and Cancel are explicit, and the two pages are saved
  separately.
- The window toolbar has icon-only minimize and close buttons, a separator, and square snap-grid choices. Dragging in a
  grid spans several cells. The grid stays open while aim or gaze is inside, and closes when both leave or on a tap
  outside.
- The whole toolbar and grid are fitted in front of every surface they overlap, and the same fitted pose is used for
  drawing and hit tests.
- The menu indicator above a window is faint, sits just above its target, and stays in front of the desktop. The menu
  lines up with the window's apparent angle.
- Magnifier controls have their own menu. The last fixed magnifier cannot be deleted. Offer to switch magnification off.
- Settings opens from the gear on the palm menu, in front of the wearer. Close and important status stay fixed while the
  content scrolls. Number fields use a numeric keyboard.

## Mouse cursor

- The cursor moves in a 2D map of upright rectangles that follows the origin's axes and does not depend on the head or the
  gaze.
- Where surfaces overlap, the front one owns the cursor. Crossing an aligned gap moves only along the crossing axis, never
  diagonally. The cursor stops at an edge with nothing beyond it.
- Map bounds come from what is visibly presented, seen from the saved seat. On the desktop a point of the map is the pixel
  seen there, in flat and curved mode. Beside it, equal angles are equal distances. The seams between screens stay exact,
  and an object that touches the visible edge of a screen touches it in the map.
- A popup or submenu lies in the map where it is seen beside the pane it opened from, wherever the head is. How far it was
  brought forward to clear other surfaces does not matter. Where a menu covers its window or a lower menu, the cursor is
  on the menu exactly where the application has the mouse in it.
- Overlap marks appear only where the shapes that are seen cover each other.
- Whatever shows a picture can be reached by the mouse. A magnifier keeps its last picture while its stream stops, starts
  again or changes its window, and stays in the map for all that time.
- The cursor keeps its position on a pane when that pane's content changes. While its pane is missing, a still cursor
  keeps its position. Moving then continues from the nearest remaining surface. When the pane returns with other bounds,
  the cursor is clamped to its nearest point.
- The real cursor has a cyan glow of constant apparent size on the surface that owns it, drawn into that surface's video
  so that nothing can hide it. Mirrored cursors look different, and the system's own marker is suppressed.
- Physical mouse speed is the same on the desktop and on supporting objects at the default scale.

## Magnifiers

- **Magnify focused window** is on by default. Magnifiers without a pin then show the window that has the focus of the host.
  Whenever the focus moves to another window, they follow, whatever moved it: a click, the keyboard or the host itself. A
  pin keeps a window.
  - Switched off, they keep their window until gaze or aim chooses another. Switched on, they show the focused one at once.
  - Panels and the desktop are not followed, and a dialog stands for its owner. A window that a magnifier is pinned to is
    not shown in a second one.
  - Following never raises a window and never asks for the focus.
  - While a window, a magnifier or a gesture is held, a magnifier's toolbar is used or Workspace is open, the change
    waits until that ends.
- **Gaze to magnify** and **Aim to magnify** also select a window, after a short dwell. Blinks and brief tracking gaps do
  not switch it. Aim to magnify also needs the [gaze check](#gaze-check). The latest choice counts: a window chosen by gaze
  or aim stays until the focus moves, and what was looked or aimed at when the focus moved has to be targeted again.
- Selecting any window of a group magnifies the owner. An owner newly chosen by gaze or aim is raised once, so that clicks
  reach the window that is visible.
- Magnifiers keep their position and size between restarts. A magnifier keeps its video surface and input collider when
  the captured window changes aspect ratio: the image is fitted inside the authored frame. On the curved desktop only a
  magnifier that is made wider than 69° may need new native geometry, on the flat one any authored resize.
- There can be four magnifiers. Then the buttons for adding one are disabled and say why. A saved layout with more is
  still shown completely.
- A new magnifier is a copy of the one whose button was pressed: same size, same turn towards the seat, directly below it,
  and further down if another magnifier is there already. It is not pinned. The button in the settings copies the newest
  magnifier. The very first one goes below the desktop, level as seen from the seat. How the head is held never matters.
- On the curved desktop, removing a magnifier and adding another creates no surface, and neither ever changes the others.
  Surfaces for magnifiers that do not exist yet are not created ahead.
- The visible image, the collider, the hit mapping and the two-hand contacts come from the same retained frame. The
  outside of a fitted image is transparent and not interactive.
- A committed size change always changes the apparent size.
- A magnifier on the curved desktop has about 37 pixels for each degree, whatever its size, so one that covers 35° or more
  has at least 1280 along its longer side. On the flat desktop it has the pixels of its window.
- A window snapped to the four-tile grid is as sharp as in the nine-tile grid. Never lower magnifier quality to reduce
  heat. A 30 FPS cap is acceptable, and 15 FPS while the headset is close to a cooling pause.
- A flat magnifier does not keep tilting with sideways head movement. The pin frame is outside the image. Pinning and
  moving are separate.
- The latest key or key combination appears as small cyan text on the window it affects, then disappears. No history is
  kept.
- Magnifiers are hidden while Workspace is open.

## Companion windows

Dialogs, menus and other windows that belong to a window appear next to it in every magnifier that shows the owner.

### Grouping

- A window belongs to the owner named by its explicit X11 transient property. That always wins.
- Never group by application, process, overlap or recent activity alone. The named exceptions are:

| Exception | Condition |
| --- | --- |
| Thunderbird Compose | Its Compose role shares a client leader with exactly one main mail window. |
| Brave extension popup | Chromium extension instance and popup role, inside exactly one browser window of the same process. |
| Bitwarden popout | That extension's popup, which may extend below its browser, matching the upper-right anchor of one browser of the same process. |
| Blender secondary window | Exactly one main Blender window in the same process. |
| VRoid file-location dropdown | An unowned override-redirect window of the VRoid class and process, inside the one dialog already owned by the capture. |
| Submenu beyond its window | A menu that names the same window as the menu below it in the stack, lies far from that window and near that menu. Chromium names the window at every level. It keeps its owner and is only placed beside the menu. |

- A detached ChatGPT window uses the same Chromium popup role and is magnified on its own. Independent browser and
  password-manager windows stay separate.

### Placement and capture

- A child near its parent keeps its offset from it. A child farther away than a tenth of the parent's size on that axis
  opens centered on the magnifier and is streamed from its own capture. Its own children keep their offsets from it. The
  host and the client apply the same limit. A submenu lies beside the menu it opened from, however far that is from the
  window.
- Each magnifier has its own copy of a child, with its own geometry and input, sharing one capture.
- A child is drawn only from a frame whose metadata matches it. A live child keeps its native surface when siblings open,
  close or change order.
- Sibling dialogs follow the host's stacking order. Where they overlap, the topmost is visible. A click on a lower dialog
  raises that dialog before the click is delivered.
- A visible child blocks gaze from the surface behind it. Focus and window actions on a child use the child's own window.
- Windows are captured with their Plasma frame and title bar. Clicks, moves and resizes account for the frame.

## Panels and shell popups

- Taskbars, the launcher, context menus and taskbar previews are drawn from their own live capture, next to the panel or
  window they belong to, in front of every magnifier and panel they overlap.
- Horizontal and vertical panels are cropped the same way, without excess margin. A preview never shows the previous
  icon's content, and single and multi-window previews use the same scale.
- A popup lies where the desktop has it, seen from the panel or popup it opened from, and touches it. A submenu has the
  scale of its menu at every level, so the pointer goes from an entry straight into its submenu. A preview that is made
  smaller to fit the view stays next to the task it opened from.
- A popup appears after it has been open for 0.2 seconds, so that one Plasma shows only for a moment is never shown. Its
  submenus then appear at once. A popup that stays keeps its place when others open or close. Panels appear at once.
- On the curved desktop all levels of a menu share one surface, for the panels and for each magnifier. Opening a deeper
  level creates no surface and does not move the levels that are open, unless it would lie beyond the surface. The first
  menu has the size, place and depth that it would have alone. If the levels together need more room than there is, all
  are smaller and none is cut off.
- The text of a menu is as sharp for a large window as for a small one, and stays so when submenus open beside it. A
  menu beyond the edge of its window may look soft for a moment, until the stream has grown.
- What lies between the menus can be seen and aimed at as if the surface were not there.

## Streaming and recovery

- The host sends one more paced frame after an isolated change, so that a decoder can deliver the last update on an
  otherwise static desktop.
- Window-based detail patches give selected windows their native resolution, whatever their size, up to a whole screen
  of 2560 by 1600. No window is scaled to fit the encoder, and the sharpening setting applies to the patch as to the
  rest of the desktop. They never cover unrelated windows, and a failed capture never erases desktop pixels. A patch
  whose stream ended, for example because the host restarted, comes back by itself while the same window is looked at.
- While a patch is shown, the desktop is drawn at its full size, and it stays so while the gaze goes from one window to
  the next.
- Encoder effort, bitrate and sharpening are adjustable.
- Connection problems, screen-update progress and cooling pauses are shown in a readable panel centered in the current
  head view. The cooling warning comes first. If only the control channel fails, the message says so.
- On a computer with several network interfaces, replies come from the address the headset contacted, or the client
  safely accepts a verified second address of the same host.
- With the USB cable attached, everything works without Wi-Fi, including magnifiers and sound. The session moves to a
  steady cable by itself and returns to Wi-Fi when the cable is unplugged, with an immediate picture and no held input.
- The desktop's sound plays on the headset while the app is in use and **Play desktop sound** is on. A failure of sound
  never affects picture or input. After a stall it continues in time with the picture instead of playing old sound.
- Opening the app while it runs returns to the running session, however it was started.
- Reconnecting refreshes the window list. The client recovers from host hangs, VPN changes, restart and sleep.
- After wake, the app reacquires Full Space and tracking, keeps its attached scene, and asks for new video. A gray scene
  is a failure even when the process is alive.
- The app does not start while the headset sleeps. It closes at once, and the next start is an ordinary one.
- Diagnostics show CPU with units, thermal state and frame rates on a translucent background in front of everything, and
  gaze does not pass through them.

## Host displays

- Outputs are identified by connector name, never by which one is primary. Rearranging keeps the priorities.
- Virtual outputs run at their lowest valid refresh rate, independently of the stream.
- The Workspace page shows the arrangement at the top and every active connector with consistent names below it, and fits
  without scrolling. Adding, resizing and removing apply per screen. Resource estimates are shown instead of fixed limits.
- Dropping a virtual screen on the Trash removes it at once. Physical screens cannot be removed. The host confirms a
  removal only after the output is inactive.
- The arrangement editor stays centered, snaps at edges and half-points, ignores movement in the last moment before
  release, and rejects overlaps and screens that are not connected to the primary one. Edits are staged until applied.
- Changes made on the host reload automatically. Disable-all and restore exist in both the tray and the headset, and the
  choice is remembered.
- The tray keeps polling cheap, pauses while hidden, and never starts input-method helpers.
