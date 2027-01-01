# Crash incidents, November and December 2026

The dated record behind [crash routes](../xr-crash-routes.md). File and task names are those of the time.

This is the architect's triage inventory. Device-log timestamps below are recorded as shown by the headset. A scenario reported by the user is a reproduction lead. It becomes a confirmed route only when the log identifies the failing process, thread and operation.

## Confirmed failures

| Failure | Observed route | Current mitigation and open work |
| --- | --- | --- |
| SplitEngine `NOT_FOUND`, unknown material instance, SIGABRT on `imp_bg_wk` | Spawn or resize a curved companion pane. The latest captured Mountlet sequence showed a replacement in the owner's child slot, reuse of that child, a new thin descendant presenting at **00:18:23.030 on Nov 27**, and the abort **49 ms later**. Earlier traces showed the same pattern after Mountlet child presentation and after a capture disconnect. The abort alone does not identify which surface owned the missing material. | Retain child slots and spherical canvases, coalesce metadata, keep atlas codecs stable and match crops to the presented frame. Use default backing dimensions for new child surfaces to avoid an immediate texture resize. Let the child present before updating desktop cutout geometry. Keep a separate collider only where the shape needs it. Live Mountlet stress remains open. Recurred at 23:19:16 local on Nov 27 (headset 02:19:16, pid 30958, material 2253) about 260 ms after a new curved shell pane `shell:23068776` attached its producer and before that pane presented. The preceding minute had created far detached child panes, but the last native create was this shell surface. Report: `.agent-artifacts/crash-reports/xr-crash-20261127-231934-pid30958.txt`. The restarted process (pid 31634, material 118) aborted again at 23:19:36 local, about 1.5 s after retiring curved shell pane `shell:23068776` generation 1 and creating generation 2, during which the producer was attached and detached twice. Report: `.agent-artifacts/crash-reports/xr-crash-20261127-232014-pid31634.txt`. The next process (pid 31852, material 674) aborted at 23:21:26 local, about 210 ms after creating curved child pane `menu:117440553` for owner 117440524 and attaching the owner capture. Report: `.agent-artifacts/crash-reports/xr-crash-20261127-232142-pid31852.txt`. |
| Same SplitEngine abort during initialization or scene transition | Cold launch and wake have both failed with this signature. Fresh launches on Nov 26 at 23:34 and Nov 27 at 00:09 produced material aborts. Some other launches recovered immediately and resumed video. | Preserve attached objects across wake, wait for spatial capabilities, retry root discovery and pace native surface creation. Keep the cold-start and wake tests independent of Mountlet. |
| Same SplitEngine abort (`unknown material instance id: 255`) after a simultaneous support-pane rebuild | **22:19:39.754 on Nov 27 (headset 01:19:39.754 Nov 28)**, pid 25594, about 30 s after a fresh install. Layout guides appeared at 01:19:38. At 01:19:39.39 the reference, magnifier and both shell panels detached their producers and retired their generation 1 surfaces in the same frame, then generation 2 surfaces were created with canvases about 1.4 times larger (reference 0.95 to 1.38 m wide). The abort hit 290 ms after the first retire, while the second shell panel was still being created. The desktop texture had also alternated between 5120x3200 and 3456x2160 in the preceding 15 s. No child pane existed. Report: `.agent-artifacts/crash-reports/xr-crash-20261127-222011-pid25594.txt`. | The wearer confirmed it on 27 November 2026: one Reset support press crashed twice in a row, first pid 30958 at 23:19:16 while creating curved shell `shell:23068776`, then the restarted pid 31634 at 23:19:36 while retiring that shell's generation 1 and creating generation 2. The same press leaves the vertical panel at the wrong size until Reset support is pressed again; the restarted vertical shell `shell:23068730` was 0.015 m by 0.535 m. Not yet mitigated. Candidates: pace the generation 2 creations through the native gate instead of the same frame, and let retired materials outlive the renderer's frame before creating replacements. Reproduce in the headset matrix. |
| SplitEngine duplicate material (`ALREADY_EXISTS`) and texture borrower assertions | Older navigation traces showed duplicate material IDs and a backing texture being released while a model creator still borrowed it. | Retain shared collider models per session, detach dependents and stop video producers before retiring materials. Verify cancelled loads, mode swaps and close/reopen sequences. |
| Filament command-buffer overflow | An earlier device trace overflowed the backend command buffer while creating a magnifier stereo surface. It recurred on 27 November 2026 at 22:55 local time (01:55 on the headset clock, pid 26680, main thread, `flush:130`, 5.8 MB used plus 2.7 MB overflow) about 100 s after a far child pane (the VS Code file picker) was recreated, during a session that had many child-pane creations. The report is `.agent-artifacts/crash-reports/xr-crash-20261127-230247-pid26680.txt`; the native journal had rotated out. | Reduce repeated native surface creation and bound mesh upload size. Capture native queue timings if it recurs. An overflow this size points to a burst of large submissions in one frame (curved child canvases or mesh uploads), not to a single surface. |
| Native custom-mesh setter SIGSEGV | Stack traces reach `nSetStereoSurfaceEntityCanvasShapeCustomMesh` through `MonitorWarp.applyShape` and the desktop compositor's shape gate. | Validate arrays and use independent triangles, retain upload buffers, coalesce shape changes and serialize them with active output drawing. Keep this separate from startup material aborts. |
| Native final teardown SIGSEGV | An earlier teardown trace faults in `nDisposeAllResources`. | Stop producers and release app-owned dependents while SceneCore is alive. Back moves the task to the background. Test real Activity finish separately from Home and normal sleep. |
| Java crash on detached XR parent | Wake/rebuild traces showed `Cannot get scale in ActivitySpace with a null parent` in workspace tracking. | Validate coordinate transforms and skip the affected frame while parenting catches up. Ordinary wake preserves the scene. |
| Auto adjust geometry exception | Two Nov 27 device traces stop in the `MonitorMesh` focus requirement when the layout solver builds a desktop footprint. | Layout and presentation share one spherical desktop builder with two explicit focus coordinates. Reject invalid geometry without publishing a partial adjustment. Replay the installed APK against representative saved layouts. |
| HUD bitmap reuse crash | Late Compose/RenderThread drawing tried to draw a recycled bitmap after diagnostics removal. | The HUD closes its draw path before bitmap reclamation. Repeat diagnostics open/close during active streaming. |
| Startup/screen-off ANR | Main thread blocked in `setExternalTextureSurfaceSize` called from the initial desktop surface callback. | Size the backing surface in the resumed frame loop. Keep this distinct from SIGABRT and decoder recovery. |
| Host Plasma session crash on Floatdesk shutdown | Removing the extra Floatdesk Hover XInput master keyboard/pointer pair coincided with simultaneous Qt XCB crashes, including KWin and the session manager. | Aim to hover must never create or remove an XInput master pair. Verify host shutdown from a private X session when changing input lifetime. |

On 30 November 2026 the crash buffer recorded the known SplitEngine unknown-material abort on `imp_bg_wk` at headset time 13:43:47 (pid 1835, material 385) and 13:57:50 (pid 4935, material 2256). Both preceded the angular-drag build. The matching native journal tails had rotated by the time of capture, so the operations that triggered these aborts are undetermined. Reports are `.agent-artifacts/crash-reports/xr-crash-20261130-111203-pid1835.txt` and `.agent-artifacts/crash-reports/xr-crash-20261130-111158-pid4935.txt`.

At headset time 14:19:17 on 30 November, pid 8644 aborted on `imp_bg_wk` with the same unknown-material signature (material 5326). The wearer reported pressing Reset support after scaling up support objects. The native journal had rotated before capture, so the last replacement is unknown. Report: `.agent-artifacts/crash-reports/xr-crash-20261130-112153-pid8644.txt`.

### Reopen after wake, 30 November 2026

The wearer reported repeated crashes opening Floatdesk after wake and recovery after closing it from the system menu. All four retained reports show the SplitEngine unknown-material abort on `imp_bg_wk`. Activity Manager logged a new process and Activity creation for each retry. The first three died roughly five seconds after Activity creation, so the loop spanned fresh processes. The fourth survived almost four minutes. The main-buffer journal had rotated for all four. The buffer does not establish the waking operation, the failing surface, or why the system-menu close helped.

| Headset time | PID | Material | Report |
| --- | --- | --- | --- |
| 14:47:22.876 | 12722 | 114 | `.agent-artifacts/crash-reports/xr-crash-20261130-115548-pid12722.txt` |
| 14:47:31.437 | 12926 | 82 | `.agent-artifacts/crash-reports/xr-crash-20261130-115548-pid12926.txt` |
| 14:47:40.451 | 13100 | 97 | `.agent-artifacts/crash-reports/xr-crash-20261130-115547-pid13100.txt` |
| 14:51:45.337 | 13286 | 2090 | `.agent-artifacts/crash-reports/xr-crash-20261130-115548-pid13286.txt` |

### Gray reopen and repeat aborts, 30 November 2026 evening

The wearer reported a gray rectangle after stand-by, followed by three crashes on reopen while the magnifier or vertical panel was appearing. Activity Manager recorded a fresh process for each reopen. SplitEngine reported an unknown material on `imp_bg_wk` in all three. The native journal tails had rotated. The gray frame’s cause and the preceding native operations remain unknown. Android reported severe thermal status during later inspection. Floatdesk’s policy still pauses at critical and resumes after sustained moderate or cooler. The logs did not establish the frequency or cause of earlier thermal pauses.

| Headset time | PID | Material | Report |
| --- | --- | --- | --- |
| 20:48:04.670 | 29231 | 120 | `.agent-artifacts/crash-reports/xr-crash-20261130-180114-pid29231.txt` |
| 20:48:14.688 | 29474 | 106 | `.agent-artifacts/crash-reports/xr-crash-20261130-180114-pid29474.txt` |
| 20:48:22.866 | 29675 | 90 | `.agent-artifacts/crash-reports/xr-crash-20261130-180114-pid29675.txt` |

### Journaled startup abort after serialized allocation, 30 November 2026 evening

At 21:20:26.921 headset time, PID 31991 aborted in SplitEngine with unknown material 131 after the updated APK was installed. Tickets 1 through 5 each logged presentation and settled before the next started. The horizontal shell panel (`shell:23068782`, ticket 6) attached its producer at 21:20:26.704, 217 ms before the abort. No presentation for that panel preceded the abort. Desktop shape submissions continued during the startup sequence, and the desktop texture resized at 21:20:24.977 during ticket 4’s settle interval. The trace confirms the abort can recur with serialized video allocations. It does not map material 131 to a surface or identify the command that invalidated it. Report: `.agent-artifacts/crash-reports/xr-crash-20261130-182034-pid31991.txt`.

Three more launches produced the same SplitEngine signature, with journal tails. Two aborted after the same fixed magnifier attached, before it presented. The third aborted after the reference pane presented, with two menu panes earlier in the sequence whose tickets timed out. This places the failure around several different surface transactions.

| Headset time | PID | Material | Last relevant sequence | Report |
| --- | --- | --- | --- | --- |
| 21:20:39.568 | 32261 | 86 | Fixed magnifier producer attached 130 ms before abort | `.agent-artifacts/crash-reports/xr-crash-20261130-182204-pid32261.txt` |
| 21:20:54.928 | 32429 | 155 | Reference pane presented 186 ms before abort, after two menu tickets timed out | `.agent-artifacts/crash-reports/xr-crash-20261130-182204-pid32429.txt` |
| 21:21:53.788 | 535 | 86 | Same fixed magnifier producer attached 47 ms before abort | `.agent-artifacts/crash-reports/xr-crash-20261130-182219-pid535.txt` |

### Startup after deferring adaptive desktop texture resize, 30 November 2026 evening

The cold-start matrix reproduced the same SplitEngine unknown-material abort at 21:47:11.692 on PID 3520 (material 74). XR was ready and the desktop and reference had presented. The fixed magnifier attached its producer about 230 ms before the abort and had yet to present. The journal shows the curved desktop’s initial texture setup only, with no adaptive texture resize before the abort. Producer detach and reattach lines logged during the abort followed its timestamp. The adaptive resize overlap is therefore unnecessary for this crash to occur. Report: `.agent-artifacts/crash-reports/xr-crash-20261130-184710-pid3520.txt`.

The same build also aborted at 21:47:23.192 in PID 3836 (material 88). The journal had rotated. Report: `.agent-artifacts/crash-reports/xr-crash-20261130-185103-pid3836.txt`.

With ordinary desktop shape submissions also gated, PID 4802 presented the desktop and panes and passed the initial cold-start check, then aborted at 21:50:04.337 (material 75). The fixed magnifier had cancelled its first source before presentation at 21:50:04.007. It reattached a different producer to the same canvas at 21:50:04.058 without a new ticket. The desktop then resized once the scheduler’s settle interval expired, 9 ms before the abort. This identifies a gap in first-presentation serialization during source changes. The abort remains asynchronous and the journal cannot map the material ID to the failed operation. Report: `.agent-artifacts/crash-reports/xr-crash-20261130-185102-pid4802.txt`.

### Restore, Reset and Mountlet follow-up, 30 November 2026 evening

The wearer reported initial stability on restart and Reset support, then instability after repeating Restore and Reset and trying Mountlet. The crash buffer has 14 SplitEngine unknown-material aborts between 22:38:43 and 22:44:59 headset time. Ten consecutive fresh processes between 22:42 and 22:44 aborted within 5 to 11 seconds of launch. The original process, PID 9264, had run for about eight minutes before its abort. The main log had rotated by collection, so there is no action-to-abort attribution for this sequence. Representative reports are `.agent-artifacts/crash-reports/xr-crash-20261130-203133-pid9264.txt` and `.agent-artifacts/crash-reports/xr-crash-20261130-203119-pid13830.txt`.

A subsequent cold launch reproduced the abort without Restore, Reset or a Mountlet test. PID 17151 aborted at 23:31:57.976. A fixed magnifier presented at 23:31:57.591 and its transaction released at 23:31:57.668 with a 300 ms settle interval. The desktop shape summary logged at 23:31:57.972. The next pane's ticket began at 23:31:58.018, after the native abort timestamp. The teardown queue had not been exercised. The trace narrows the sequence to resumed desktop shape work after a magnifier presented. It cannot identify the invalid material or command. Report: `.agent-artifacts/crash-reports/xr-crash-20261130-203203-pid17151.txt`.

An immediate relaunch, PID 17450, aborted again at 23:32:10.639. The reference pane’s transaction released at 23:32:10.281. A fixed magnifier acquired the next ticket at 23:32:10.582 and submitted its create call at 23:32:10.627, 12 ms before the abort. No desktop shape submission is identified between the tickets in this trace. Report: `.agent-artifacts/crash-reports/xr-crash-20261130-203305-pid17450.txt`. Geometry logging is now rate-limited, and crash reports include layout action context alongside wake state.

The Mountlet child never became visible to the wearer, so its open/close acceptance check could not begin. This matches the known exact-size crop mismatch documented in the regression requirements. The current incident did not preserve per-frame crop logs.

### Reset support after Restore with layout context

On an established process (PID 21260), Restore reported success at 00:22:37.996 headset time. Reset support applied at 00:26:35.610. Two replacement magnifiers then presented and settled. SplitEngine aborted at 00:26:37.040. The app subsequently journaled the vertical shell panel’s previous canvas retirement at 00:26:37.062 and new canvas creation at 00:26:37.164. The renderer abort was asynchronous. This sequence implicates the transition period, with no material ID mapping to a particular surface. Subsequent launches also aborted. PID 21891 aborted shortly after the horizontal panel settled and PID 22179 while another magnifier was being initialized. Reports are `.agent-artifacts/crash-reports/xr-crash-20261130-212928-pid21260.txt`, `.agent-artifacts/crash-reports/xr-crash-20261130-212928-pid21891.txt` and `.agent-artifacts/crash-reports/xr-crash-20261130-212929-pid22179.txt`.

After the staged texture initialization build, the wearer reported that Reset support appears to have stopped crashing. The full stress sequence remains open.

### Filament overflow during surface-count collection, 1 December 2026

The T1.6 measurement build’s first process (PID 9599) ran about 35 minutes before a Filament backend command-stream overflow at 15:13:37 headset time. Filament reported 3,572,928 bytes used and 427,200 bytes overflow. The journal had rotated, leaving no preceding surface-count or lifecycle lines to attribute the abort. The restarted process was running when checked. This is an interrupted measurement run. Report: `.agent-artifacts/crash-reports/xr-crash-20261201-125446-pid9599.txt`.

### Mountlet pointer entry after compositor glow change, 2 December 2026

The wearer confirmed the cyan glow was visible throughout Mountlet Files and reported one crash while opening and moving into it. PID 6752 aborted in SplitEngine with unknown material 4256 at 02:47:15.948 headset time. The live cursor trace shows the first child copy presented and took physical cursor ownership. The second child copy attached its producer at 02:47:15.563, about 385 ms before the abort, and both copies logged producer detach before the abort. The live trace does not resolve material ownership. Reports: `.agent-artifacts/crash-reports/xr-crash-20261202-000123-pid6752.txt` and `.agent-artifacts/native-repro/physical-cursor-20261201T232520.log`. The wearer said the physical-mouse wobble improved and deferred further tuning.

### Magnifier resize in Layout, 2 December 2026

PID 16395 logged a magnifier gesture at 18:28:57.141 headset time. Ticket 10 retired the old curved canvas and created its replacement at 18:28:57.291. The replacement attached its producer at 18:28:57.599. Layout corner surfaces were created during the same ticket, including one at 18:28:57.651. The SplitEngine error timestamp was 18:28:57.679, with unknown material 4756. The app journal subsequently logged presentation at 18:28:57.722 and disposal of the old magnifier corners at 18:28:57.733–57.744. The crash-buffer tombstone arrived later. The journal establishes that corner allocation overlapped the transaction before the error. It cannot resolve the failed material to a surface. The next build defers corner allocation and shape submissions during video transactions and their settle interval. The wearer confirmed the curved Layout resize check passed with that build. Report: `.agent-artifacts/crash-reports/xr-crash-20261202-153017-pid16395.txt`.

### Mountlet Files collider initialization, 2 December 2026

PID 10829 logged a Filament backend command-stream overflow at 01:32:56.219 headset time, 3,379,888 bytes used and 234,160 bytes overflow. One Mountlet Files copy held ticket 10. It retired the previous child canvas, created the curved replacement at 01:32:56.067, set 1448 × 1448 texture dimensions at 01:32:56.148 and began collider creation at 01:32:56.216. The other copy was queued. The journal ends before producer attach or first presentation. The trace locates the failure near the collider initialization of a single serialized replacement. It does not establish which renderer command exhausted the buffer. After reopening, the wearer briefly saw the child overlap and appear behind the parent before placement corrected itself. The next build refreshes the requested child placement after the scheduler wait so the aperture uses the latest parent submission. Report: `.agent-artifacts/crash-reports/xr-crash-20261202-224033-pid10829.txt`.

On 3 December the wearer saw no crash but reported that short Mountlet Files windows rendered behind both magnifiers until a tall Files window opened. PID 14902 recorded both child canvases being replaced for the tall extent at 03:39:22–23 headset time. Shorter windows then reused the larger canvases. The aperture's foreground depth calculation previously used the smaller logical sampling grid, which could overestimate the nearest depth of the retained native triangles. The chord bound correction alone did not resolve the wearer’s depth issue.

A later run on 3 December reproduced the placement issue after the native chord fix. SplitEngine reported unknown material 423 at 04:12:23.229 headset time in PID 16310. Both retained children had hidden and detached their capture; a desktop shape summary immediately preceded the error. Ticket 20 reattached one existing child output after the error timestamp, with no new child canvas allocation recorded around the abort. The restarted process replaced both child canvases when the tall Files window opened, then paused video at Android thermal level 4 at 04:14:44.625. This verifies critical thermal pressure during the run. It does not isolate a cause for the pause. The wearer subsequently confirmed that fitting ahead of the parent's full retained canvas bounds put the short child in front. The crash and thermal routes still need investigation. Report: `.agent-artifacts/crash-reports/xr-crash-20261203-011716-pid16310.txt`.

## Desktop shape crash follow-up, 3 December 2026

The wearer reported successful support rescaling, Reset support and magnifier resizing with Mountlet Files open. The device crash buffer also held two earlier Floatdesk failures. The triggering actions are unknown.

- PID 16757 aborted at 19:20:52 headset time. SplitEngine reported that renderable entity 1334 did not exist. Report: `.agent-artifacts/crash-reports/xr-crash-20261203-175211-pid16757.txt`.
- PID 18468 faulted at 20:28:54 headset time with SIGSEGV in Impress while `MonitorWarp.applyShape` submitted a custom desktop mesh. The stack includes `DeskConnection.tryDesktopShapeUpdate` and `NativeMeshBudget.trySubmit`, confirming it used the existing gate. No native journal for that PID survived in the main buffer, so the mesh generation, preceding transactions and the user action are unknown. Report: `.agent-artifacts/crash-reports/xr-crash-20261203-175159-pid18468.txt`.

The compositor already serialized mesh submissions with EGL draws. Its primary output and mirror binding and teardown could still run alongside a submission. Those operations now share the draw lock. The XR thread retries on a later frame if the lock is held, and closed compositors decline submissions. This closes an identified race. The available crash stack cannot establish whether that race triggered the fault. On the installed build, the offscreen headset checks passed EGL output handoff, idle decoder switching and sharpening. The XR cold-start check observed desktop attachment, journal output and a presented pane in PID 25441. Report: `.agent-artifacts/headset-matrix/matrix-20261203T181525.md`. Wearer verification of curved desktop resizing and projection switching is pending.

## Additional command-stream overflows, 3–4 December 2026 headset time

- PID 21993 aborted at 21:14:26 on 3 December. Filament reported 3,185,024 bytes used and 39,296 bytes of overflow. Report: `.agent-artifacts/crash-reports/xr-crash-20261203-222907-pid21993.txt`.
- PID 3605 aborted at 00:37:57 on 4 December. Filament reported 3,660,176 bytes used and 514,448 bytes of overflow. The process had passed the cold-start matrix before the failure. Report: `.agent-artifacts/crash-reports/xr-crash-20261203-222908-pid3605.txt`.

The main buffer had rotated before either report was collected. The stacks identify Filament command-stream exhaustion. The preceding SceneCore operations and any wearer action are unknown. The later PID 9183 was running when the reports were collected.

## Full standby wake abort, 4 December 2026

The wearer reported that Floatdesk briefly resumed and closed. Android recorded a wake from `Asleep` at 04:40:25.583 headset time, after a brief don/doff transition. PID 9183 resumed its activity at 04:40:31.458 and aborted about 0.59 seconds later on the Impress worker. SplitEngine reported `Renderable doesn't exist for entity: 1397`. Android then recorded a native crash and process death. This is the same missing-renderable signature as PID 16757, now with a confirmed full-standby wake sequence. The app's main buffer had already rotated. The entity's app owner and the native operation leading to the abort remain unknown.

Crash report: `.agent-artifacts/crash-reports/xr-crash-20261204-014243-pid9183.txt`. System and activity timeline: `.agent-artifacts/wake-traces/20261204-pid9183.log`.

The next wearer run on 4 December recovered from full standby. Android logged a wake from `Asleep` at 09:41:03.431 headset time. PID 14518 recovered scene generation 0 at 09:41:11.745 and reacquired tracking. The desktop reference presented at 09:41:12.266, followed by both magnifiers and the shell panels. The wearer confirmed successful resume. The same process and scene generation survived this attempt. The earlier missing-renderable abort remains intermittent. Trace: `.agent-artifacts/wake-traces/20261204-success-pid14518.log`.

## Full standby reference collider overflow, 4 December 2026

Headset wake from `Asleep` began at 16:11:22.180 headset time. PID 25677 resumed at 16:11:29.224 and aborted at 16:11:30.238. Filament reported 3,897,904 bytes used and 752,176 bytes of overflow. Reference ticket 19 retired generation 3, created the curved generation 4 canvas, set its texture size, disabled the video collider and began creating the separate curved collider 3 ms before the abort. Other pane replacements were queued. The reference had yet to present. This is a captured recurrence near collider creation within a serialized replacement. The journal does not identify which preceding renderer commands filled the buffer. Report: `.agent-artifacts/crash-reports/xr-crash-20261204-131915-pid25677.txt`.

## Context-menu and wake crash reports, 10 December 2026

The wearer reports repeated crashes around magnified context menus and sleep resume. The latest retained Floatdesk crash, PID 3506 at 12:33:35 headset log time, was a Filament backend CommandStream overflow during flush. Filament reported 4,530,224 bytes used and 1,384,496 bytes of overflow. No matching native journal or activity context survived in the main buffer, so this report cannot associate that abort with either wearer route. Report: `.agent-artifacts/crash-reports/xr-crash-20261210-112434-pid3506.txt`.

## Saved-layout restore and shell material abort, 10 December 2026

On build `7deb70c`, PID 25554 applied Reset support at 15:14:46.358 headset log time and saved the same dimensions for both Mountlet slots. The wearer confirmed the reset size looked correct. At 15:14:54.539, `LOAD_1` applied, followed by serialized transactions 40–47 for the reference, magnifiers, companion panes and shell panels. Ticket 47 retired shell pane `shell:12583024` generation 4, then created generation 5 at 15:14:59.681. The producer attached at 15:14:59.835. The pane presented and enabled video and collider at 15:15:00.246, and the ticket settled at 15:15:00.258. SplitEngine aborted at 15:15:00.417 on unknown material instance 1123, 171 ms after presentation. No subsequent transaction start appears in the retained journal before the abort. The last journaled pane was a shell panel in the restore batch. The journal does not map material instance 1123 to an entity, so it cannot identify the invalid material’s owner or establish whether retirement or first reveal triggered its use. The next process applied Reset support with matching slot dimensions again. Report: `.agent-artifacts/crash-reports/xr-crash-20261210-121622-pid25554.txt`.

### Crash capture after the restore abort

The persistent host service captures the main, system and crash buffers, including wake and layout actions and available renderer warnings. The crash reporter merges that capture with the device buffer for the crashed process. Pane events now correlate the app’s video entity and shape with its output surface, capture epoch, first presented frame and retirement. Collider events correlate the collider entity, parent and shared GLTF model. The checked SceneCore surface interface does not expose SplitEngine material-instance IDs. App object identities can separate the generations and resources that were active at failure. Exact attribution of an unmatched material ID requires renderer-side diagnostics.

## Mountlet magnification and desktop shape submission, 10 December 2026

The wearer reported a crash while magnifying Mountlet on build `84c5d49`. PID 3388 presented both parent magnifiers for owner 71303180 with the same frame and source size. The two curved mirrors of child 71303211 staged their 1448 × 1448 backing textures under separate tickets. The compositor matched the 540 × 1221 crop and presented the same child frame in both mirrors. The second mirror presented at 19:28:41.792 headset log time and ticket 12 settled at 19:28:41.800. At 19:28:42.167 the retained curved desktop submitted a 5,679-vertex shape. SplitEngine aborted 2 ms later on unknown material instance 1233. This narrows the sequence to a desktop shape submission after successful child presentations. The next diagnostic build includes the desktop entity and shape identity, cutout counts and fingerprints, and the focus, intrusion and placement triggers on detailed shape entries. Repeated shape submissions keep the existing summary rate. The trace cannot resolve the renderer material ID or prove the preceding submission caused its use. No saved-layout restore appears in this failure sequence. The device main buffer had already rotated; the host capture retained the operation journal and renderer error. Capture: `.agent-artifacts/native-repro/20261210-mountlet-pid3388.log`.

### Automatic crash reports during ordinary use

On the development host, `floatdesk-xr-log.service` keeps capturing while ADB is available. Its capture includes `FloatdeskNative`, `FloatdeskLayout`, `Floatdesk`, `FloatdeskWake`, `FloatdeskDrag` and `FloatdeskCursor`, along with the crash tags. Minute `soak_sample` lines use `Floatdesk` and survive logcat rotation in the host journal. The companion user service `floatdesk-xr-crash-watch.service` runs `scripts/watch-xr-crashes.py` and saves a bounded report when a Floatdesk native or Java crash header arrives. It waits briefly for the tombstone stack and retries once if the first collection fails. Reports retain the last 50 incidents under `.agent-artifacts/crash-reports/`. The reporter also recovers preceding lines from the host journal when the device buffer has rotated. Collection depends on the host user services and headset connectivity. An already captured crash remains available after disconnect. Renderer material ownership is limited to the identifiers the platform logs.

## Reported routes to keep in the device matrix

- Open and close Workspace, especially while a curved pane is visible. Enter Layout with guides and resize handles active. Toggle diagnostics during active streaming.
- Switch flat to spherical and back while magnifying. Add, remove or re-enable a magnifier or desktop reference. Switch between portrait and landscape sources and open a child while the owner capture is restarting.
- Open a taskbar preview, system launcher or context menu. Rapidly change hovered icons, swap single/multiple-window previews, and open nested menus from a magnified Mountlet child. Exercise input, rapid redraws and closing the popup from the headset and host.
- Test long standby, normal wake, activity finish and force-stop/relaunch separately. A gray scene after wake is a recovery failure even when the process remains alive. Recovered video frames do not prove valid native input.
- Severe or critical thermal load has correlated with system-wide stutter and some reported crashes. Thermal state, stream FPS and memory do not identify the crashing operation. Host GPU hangs and subsequent loss of connection are separate incidents. Earlier host logs showed Intel GPU invalidation timeouts. Causality with Floatdesk was unresolved.
- Pinch-drag/release and rapid gesture sequences were reported around earlier crashes. No retained trace establishes pinch timing as the cause. Reproduce while tracking video and material activity from the same process.

For each recurrence, run `python3 scripts/xr-crash-report.py` outside the sandbox before clearing logcat or relaunching. It pairs the crash-buffer stack with the `FloatdeskNative` journal lines from the same PID; the journal records each native operation before it runs, so its last lines precede the failing call. Otherwise capture a bounded crash-buffer stack and the preceding pane create, resize, present, hide and release events. Record app build, PID, projection mode, capture owner, child and surface generation. For a native material abort, correlate both the failed ID and the desktop shape submissions following first presentation. Visit [the architect handoff](architect-handoff-2026-12.md), [the reliability review](reliability-2026-11-18.md), and [XR regression requirements](../xr-regression-requirements.md) for the surrounding implementation constraints.

## Mountlet material aborts and desktop setter fault, 11 December 2026

The wearer confirmed the wide-to-tall magnifier transition on build `6521717` after two crashes while magnifying Mountlet.

- At 18:07:31.613 headset time, PID 18928 aborted on `imp_bg_wk` with unknown material 1373. Both Mountlet parent panes had presented. The first curved Files child attached its producer at 18:07:31.328 and presented at 18:07:31.365, 285 ms and 248 ms before the fatal signal. Its ticket settled at 18:07:31.375. The desktop cutout update at 18:07:31.720 and the second child's ticket at 18:07:31.727 are after the fatal signal. They cannot explain this abort. The journal cannot map material 1373 to an entity. Report `.agent-artifacts/crash-reports/xr-crash-20261211-151122-pid18928.txt`.
- At 18:07:46.186, restarted PID 19277 aborted on `imp_bg_wk` with unknown material 93. The tombstone survived. The preceding app journal is missing from ADB and falls inside a 17-second gap in the host journal. The preceding ten seconds recorded nearly 17,000 platform `native` messages alongside 48 Floatdesk native journal messages. The development host now captures fatal platform-native messages and retains the Floatdesk, layout, wake, Java and tombstone streams. Report `.agent-artifacts/crash-reports/xr-crash-20261211-151132-pid19277.txt`.
- An independent, earlier crash at 14:59:25.473 in PID 11757 was a main-thread SIGSEGV in `nSetStereoSurfaceEntityCanvasShapeCustomMesh`. The stack reaches `MonitorWarp.applyShape`, `VideoCompositor.tryShapeUpdate` and the shared native mesh budget. The trigger is unknown. The journal shows about seven to nine desktop mesh submissions per second in the preceding 15 seconds. Report `.agent-artifacts/crash-reports/xr-crash-20261211-115928-pid11757.txt`.

The crash reporter now stops app context at the fatal signal when available. It keeps 50 reports by default, matching the crash watcher.

**Foreground standby observation.** On 11 December, the headset reported `stay_on_while_plugged_in=0` and `mStayOn=false` while USB was connected. WindowManager listed Floatdesk's MainActivity as the window holding the screen on. The activity sets `FLAG_KEEP_SCREEN_ON`. The host logger was running ADB logcat. This snapshot identifies the foreground activity's screen-on request and does not establish whether logging affects deeper standby. Leave capture active and collect the next naturally occurring wake.

### Full-standby missing-renderable recurrence, 21 December 2026

The wearer confirmed the combined pointer-routing and desktop-grab migration and reported a crash on wake. PID 14508 had lived 43,628 seconds. At 15:59:26.979 headset time (12:59:26.979 CET), XR readiness became true. Scene recovery started at 15:59:27.001, tracking configuration completed at .029, eye resources refreshed at .075 and tracking resources were reacquired at .076. At .129 the Impress background worker aborted in SplitEngineBridge with `NOT_FOUND: Renderable doesn't exist for entity: 1305` (SIGABRT). XR activity origin change notifications also appeared during recovery. The first subsequent journaled shape summary was at .404, and reference retirement began at .412, after the fatal signal. Reference allocation at .453 cannot have caused the abort. The existing attached scene generation was zero. This matches the 4 December full-standby signature; the identity and operation of the stale native renderable remain unknown. The trace does not justify another surface-retirement policy change. The app restarted as PID 20753.

Reports: `.agent-artifacts/crash-reports/xr-crash-20261221-130727-pid14508.txt`, `.agent-artifacts/native-repro/20261221-wake-pid14508.log`. The 128-minute overnight trend reached eight live and five retired canvases with normal thermal status while paused. ADB was unavailable after the last standby sample, so the host journal lacked the wake sequence. The retained device buffers supplied the evidence.

The host logger now dumps the retained crash buffer on each ADB reconnect before starting the usual bounded streaming tail. Its user-service drop-in is `~/.config/systemd/user/floatdesk-xr-log.service.d/crash-replay.conf`, with `ExecStartPre=%h/Android/Sdk/platform-tools/adb logcat -b crash -d -v threadtime -s AndroidRuntime:E DEBUG:F libc:F`. The watcher deduplicates replayed incident headers against saved reports and retries failed collection. The reporter now includes drag, cursor, native fatal and libc lines and uses the fatal signal as the context cutoff when available across captured buffers. It also uses a single Floatdesk info-level filter, recovering the preceding informational recovery lines that the repeated severity filter had excluded. Both host services were restarted and confirmed active. Passive capture continues; no forced sleep or repeated crash attempts were requested.


### Thunderbird Compose open, 21 December 2026

The wearer reported a crash when opening the Compose subwindow. The persistent crash watcher automatically saved `.agent-artifacts/crash-reports/xr-crash-20261221-131425-pid20753.txt`. PID 20753 aborted on the Impress background worker at 16:14:24.011 headset time (13:14:24.011 CET), with SIGABRT and SplitEngineBridge `NOT_FOUND: Attempt to use unknown material instance id: 6849`. The host X11 snapshot afterward confirmed Compose XID 130024040 (0x7c00268) and the main Mail XID 130023446 (0x7c00016).

The preceding journal shows three copies of Compose, one per magnifier, using the shared owner capture. Each matched the 860 × 800 crop and presented on its own native surface at 16:14:22.279, 22.982 and 23.629. The final copy's canvas was created at 23.379, its producer attached at 23.581, and its ticket settled at 23.645. The abort followed that presentation by 382 ms and producer attachment by 430 ms. The allocations were serialized and each copy presented. This is another occurrence of the unknown-material companion-window route, distinct from the missing-renderable wake signature. The journal cannot identify material 6849's owning entity or establish which native operation became invalid. Keep the T1.4 gate open and preserve the automatic report.

After restarting, the wearer reported a separate issue with several co-located Attach file selection dialogs, recorded in the regression requirements and architect handoff. The capture does not establish that the dialog-order issue caused the earlier Compose-open abort.

### Shell popup command-stream overflow, 21 December 2026

An automatically collected report records PID 22005 aborting at 16:52:02.310 headset time (13:52:02.310 CET), on the main thread with a Filament backend CommandStream overflow in flush (5,134,880 bytes used, 1,989,152 bytes overflow). The prior shell pane `shell:12583018` generation 5 was hidden at 16:52:01.237, detached from its producer at .592, and retired under ticket 95 at 16:52:02.125. Generation 6's canvas was created at .167, texture size set at .249, and the last journal line was collider creation at .308, 2 ms before the fatal signal. Fourteen canvases were live, thirteen retired, zero released. This is a recurrence of the command-stream overflow route during curved shell popup replacement. The wearer action is unknown and the collected trace does not establish a safe immediate lifetime or command-buffer fix. Report: `.agent-artifacts/crash-reports/xr-crash-20261221-135204-pid22005.txt`. Continue ordinary-use capture.

### Gray wake recurrence after deferred batch, 21 December 2026

The wearer reported a gray rounded rectangle on wake and recovery after removing the app task manually. Android exit history records PID 26847 (installed at 14:08 CET) exiting at 16:49:30 CET with USER REQUESTED / REMOVE TASK. There is no native abort for that PID. ADB had dropped during standby, and the PID's main-buffer log had rotated by reconnection. The host recovered ADB without further wearer action. The next process, PID 29970, recorded a successful readiness transition and presented shell and magnifier frames at approximately 17:13 CET. The symptom's exact failed stage is unknown.

The recovery path now uses Activity resume/pause directly from MainActivity, reconciles the XR lifecycle and spatial capabilities while the awake foreground Activity is waiting for readiness, and re-resolves the actual probe surface's parent on wake. The current attached root is retained and the existing detached-root recovery remains in use. Wake transitions, readiness reconciliation, Full Space requests, and root discovery survive in the bounded private `files/wake-history.log` as well as logcat. Retrieve it with `adb shell run-as dev.floatdesk.client cat files/wake-history.log`. This is a targeted recovery hardening change. The gray rectangle still requires wearer verification during ordinary wake.

ADB reconnect also recovered two older native incidents predating the deferred batch. PID 8513 aborted at 02:52:25.300 headset time on the Impress worker with missing renderable 1194, after the recorded screen-off transition at 23:51:42.798. PID 12289 aborted at 03:33:59.910 headset time with a Filament command-stream overflow. Its preceding journal had rotated. Reports: `.agent-artifacts/crash-reports/xr-crash-20261221-171257-pid8513.txt` and `.agent-artifacts/crash-reports/xr-crash-20261221-171309-pid12289.txt`. Neither report corresponds to the gray wake process.

### Thunderbird stacked attachment dialogs, 21 December 2026

The wearer reported repeated crashes with two Attach dialogs open. Four automatically saved reports record SplitEngine unknown-material aborts in PIDs 5800, 6396, 6667 and 6941 at headset times 23:13:09.213, 23:13:27.420, 23:13:41.285 and 23:14:01.130. Reports are `.agent-artifacts/crash-reports/xr-crash-20261221-201312-pid5800.txt`, `xr-crash-20261221-201340-pid6396.txt`, `xr-crash-20261221-201354-pid6667.txt`, and `xr-crash-20261221-201413-pid6941.txt` in the same directory. The material IDs cannot be correlated to the app's surface identities. In PIDs 6396 and 6667, a desktop cutout mesh was submitted 3 ms and 7 ms before the fatal signal. PID 5800's last journal entry was a detached dialog canvas creation 16 ms before the abort. PID 6941's last entry was a detached dialog presentation settlement 321 ms before the abort. These are correlated operations, and the asynchronous worker trace does not establish which submission caused the failure.

The live X11 snapshot showed Compose 0x7c00310 and two KDE portal Attach dialogs 0x5400098 and 0x540009d, both transient for Compose, both at (100,120) with size 640×480. The latter appeared above the former in _NET_CLIENT_LIST_STACKING. The compositor log identifies both as detached children, with separate capture surfaces per magnifier. A restart reproduced failures while those children were queued or presented. Preserve these reports for the native lifetime investigation.

### Full-standby missing-renderable crash, 22 December 2026

PID 26732 aborted at 14:58:55.795 headset time with SplitEngineBridge `NOT_FOUND: Renderable doesn't exist for entity: 1244`. The persistent wake trace shows the Activity resuming at 14:58:55.093, XR readiness becoming true at .489, scene recovery starting at .554, and the retained workspace probe resolving parent 121501767 at .595. The abort followed the probe about 42 ms later, before `scene recovery root_attached=true` could be recorded. The scene generation was still zero. This is a confirmed full-standby wake crash, not just the previously reported gray rectangle. No app native operation was journaled between the probe and abort; the failing renderable is not mapped to an app surface. Report: `.agent-artifacts/crash-reports/xr-crash-20261222-122331-pid26732.txt`.

The replacement process, PID 31979, is currently receiving and rendering video. A passive packet capture during the reported persistent connection warning showed client control datagrams arriving on Wi-Fi at host address 192.168.1.98:47000, while replies left the host's other interface as 192.168.1.137:47000. The client pins its peer to the discovered address and rejects the different source address. The host has both interfaces on 192.168.1.0/24. Android logs repeated ten-second control-socket timeouts while video packet and render counters continued. This explains the persistent warning and likely stale window metadata; it does not yet prove the failed raise operation. The report contains no post-wake native allocation evidence that identifies entity 1244.

### Unknown-material aborts near guide-model creation, 23 December 2026

The wearer reported two crashes while aiming a magnifier with both hands. Both crashes were asynchronous SplitEngine aborts on `imp_bg_wk` with `NOT_FOUND: Attempt to use unknown material instance id`:

- PID 27256 aborted at 15:04:59.244 headset time with material 2789. The last journaled operation was an axes connector request at 15:04:59.100. The support pane had active hand hover. A 26-part `guide-group` was created at 15:04:58.760, followed by two `grab-contact` model entities at .927 and .934. No pair lock was logged in this process.
- Restarted PID 29338 aborted at 15:05:20.160 with material 199. A 26-part guide group was created at 15:05:19.594, followed by grab-contact entities at .774 and .781. The final journaled operation was guide ink texture sizing at .889. This process also had support-pane hover but no pair lock before the abort.

These timings make the lazy two-hand guide renderables a concrete lead, but do not map either material ID to a guide or prove causation. `GrabGuideRenderer.newGroup` creates 26 `GltfModelEntity` children in one update; before the follow-up change, the journal recorded only a group summary, not each child creation. It now records the root and every child index/model before the native call. No guide geometry or gesture policy changed. After the second crash, PID 29588 stayed alive and logged a support-pane pair lock at 15:05:51.179, followed by 44 pose/presentation samples; 43 passed the `apply` decision. That later successful path does not explain the two aborts or confirm visible movement. The follow-up build also corrected the millimeter scale in the displacement trace. Android assembly and lint passed; the build is installed and resumed as PID 30103.

Reports: `.agent-artifacts/crash-reports/xr-crash-20261223-120819-pid27256.txt` and `.agent-artifacts/crash-reports/xr-crash-20261223-120725-pid29338.txt`. Raw captures: `.agent-artifacts/crash-reports/twohand-support-20261223-main-buffer.txt`, `twohand-support-20261223-crash-buffer.txt`, and `twohand-support-20261223-system-buffer.txt`. Preserve this as a separate occurrence of the unknown-material route. The reports show that neither process got as far as pair acquisition, so the abort cannot be attributed to `TwoHandState.advance`.

The wearer clarified the actual sequence: with both hands aimed at an object, the second ray does not appear; the first ray disappears shortly afterward while the app is still alive. Keeping both hands aimed then leads to a crash, while moving away from the object after the rays disappear prevents the crash. This occurs with the desktop as well as support objects, so the aimed target does not distinguish the failure. Ray loss precedes the crash. The pose/scale transform was not observed to start in these crash processes, but the shared two-hand beam/preview renderer remains a candidate.

PID 2931 aborted at 17:55:36.173 headset time on unknown material 542. Its log has valid right- and left-hand pane input samples through 17:55:36.167, six milliseconds before the fatal abort, but the previous build did not record the rendered aim-ray set or per-beam visibility. It created generic `target=ink` surfaces at 17:55:35.547, .767 and .870, alongside a 26-part guide group starting at .608 and two grab-contact model entities at .786 and .793. The generic ink records do not say whether they belonged to left/right aim beams or grab tethers. The guide group and ink surface creation are correlated with the failure window; neither is proven to own material 542. The guide pool's paced model creation is a mitigation, not device-confirmed. New diagnostic logging names the aim-ray set and left/right aim and grab beam allocation and visibility transitions without changing render behavior. Report: `.agent-artifacts/crash-reports/xr-crash-20261223-145931-pid2931.txt`.

PID 10314 aborted at 20:01:22.185 headset time on unknown material 670. Its trace finally resolves the user's precursor: `aim-ray-set sides=[]` at 20:01:21.528, the last guide-group children at .565, .659 and .757, then a `grab-beam-left` SurfaceEntity create at 20:01:22.109. That beam was parented and enabled at .132, 23 ms after creation; a grab-contact model was created at .133. SplitEngine aborted 53 ms after the beam create and 52 ms after it was enabled. This supports a native resource readiness race in the shared guide renderer: the preview keeps creating/using native material-backed objects after the visible aim rays are gone, and moving away can interrupt that path. The material ID is still not mapped, so the trace cannot prove which object owns it.

The guide renderer now uses one left/right native beam pair for both ordinary aim and grab tethers. It prewarms the pair while idle through `DeskConnection.tryAuxiliarySurfaceUpdate`, then reuses those submitted entities when the two-hand preview takes over; it cannot allocate a grab beam during the hold. New beam surfaces stay unparented until their canvas and material have had the 300 ms settle interval. The retained 28-part guide group includes both contact markers, removing the late `grab-contact` model creates seen in the earlier trace. Those changes did not stop the route. The prewarm build running as PID 12151 aborted at 20:40:51.125 headset time with unknown material 2414. Layout entry was logged at 20:40:48.701. Both aim rays were present at .768, then the guide-group root and model part 0 were created at .807–.809; parts 1, 2 and 3 followed at 20:40:50.891, 20:40:51.006 and 20:40:51.098. SplitEngine aborted 27 ms after part 3. In the same interval, corner surfaces were created and their collider and pointer components attached immediately, while axis surfaces were serialized separately. No two-hand pair lock was logged, so this report did not reach the pose/scale manipulation path. It does show the two-ray preview starting lazy guide-model creation. Corner setup was not using the shared transaction gate, and the model children had only local pacing. The combined evidence now points to an unsafe native creation/activation overlap in the shared guide renderer, with corner surfaces as a concurrent contributor; the material ID still cannot be mapped to one entity. The latest fix routes guide-group roots and children through the shared auxiliary transaction gate and stages corner texture creation separately from collider/pointer attachment. Android assembly and lint pass. The updated APK is installed and resumed as PID 13847; the headset two-hand sequence has not yet been observed on this build. Report: `.agent-artifacts/crash-reports/xr-crash-20261223-174319-pid12151.txt`. Keep the route open until the reported two-hand sequence survives.

### Filament command-stream overflow during desktop layout resize, 22 December 2026

The wearer confirmed that the desktop's four corner handles are visible and resize the desktop, then reported a crash during that testing. PID 10365 aborted at 20:48:04.173 headset time after 1,921 seconds of process uptime. The main thread received SIGABRT from Filament `Backend CommandStream overflow` in `flush`: 5,934,496 bytes were in use and the command stream overflowed by 2,788,768 bytes. The native stack was entering `ImpressApiImpl.nCreateStereoSurfaceEntity`.

The journal's final operation at 20:48:04.052 created the top-right corner surface for magnifier `43ad70e4-0f2e-4cba-a0dd-fd5b9dccc729`. In the preceding seconds, the curved desktop entity `99661304` received repeated mesh shape submissions at roughly 200 ms intervals, each with about 4,750–4,920 vertices and changing foreground cutout hashes. Desktop resize gesture snapshots were recorded at steps 40/40 at 20:47:58.737 and 20:48:03.259. This ties the incident to active desktop layout and repeated curved-mesh updates, but the asynchronous Filament flush does not show which queued command exhausted the buffer. The final corner allocation is correlated and is not proof that the new handles caused the abort.

Report: `.agent-artifacts/crash-reports/xr-crash-20261222-174849-pid10365.txt`. Keep the command-stream route open for ordinary-use capture. This report alone does not isolate a safe fix; a later layout-entry trace identified a separate burst of auxiliary surface creation and led to the shared transaction gate below. It does not yet explain the repeated desktop mesh churn in this resize incident.

### Filament command-stream overflow entering Layout, 22 December 2026

PID 12188 aborted at 21:08:58.912 headset time (18:08:58.912 CET), after 1,250 seconds of process uptime. Filament reported a backend CommandStream overflow in `flush` (3,598,080 bytes used, 452,352 bytes overflow). The stack was in `ImpressApiImpl.nCreateStereoSurfaceEntity`.

On the main thread, five auxiliary surface creates were journaled in the 297 ms before the abort: an axis at 21:08:58.475, the origin sphere at .501, the origin collider at .545, another axis at .624 and a third axis at .772. The fatal signal followed the final axis creation 18 ms later. The wearer reported this happened while entering Layout. `WorldLayoutAxes` and the origin visuals in `GrabGuideRenderer` created these surfaces outside the shared native surface transaction gate, so the operations could interleave with each other and with curved desktop mesh updates. This trace directly supports serializing those layout-specific creates; unlike the earlier resize report, it identifies a concrete burst on the failing route.

The layout axis planes, origin sphere and origin collider now use `NativeSurfaceSubmission`, which acquires the shared video-surface transaction ticket and submits through `DeskConnection.tryNativeMeshUpdate`. Successful creates hold the shared settle interval before another surface transaction can begin. Origin visual and hit-target creation take priority over decorative axes. `jvm-native_surface_lifecycle` and the Android build/lint pass. The updated debug build was installed and launched on the headset on 22 December; process 13773 was running at the immediate check. Layout-entry visual and wake behavior still need wearer confirmation.

Report: `.agent-artifacts/crash-reports/xr-crash-20261222-181110-pid12188.txt`.

### Gray screen with spatial capabilities withheld after wake, 22 December 2026

The wearer reported the gray screen again. This occurrence did not produce a process crash. PID 14910 remained alive and resumed twice, at 23:10:34 and 23:13:24 headset time (+04:00). On both resumes, the XR session lifecycle was resumed, but `scene.spatialCapabilities` never regained `SPATIAL_UI` and `SPATIAL_3D_CONTENT`. The app therefore kept `sceneActive=false`, rendering disabled, and created no live video panes. `FloatdeskWake` records Full Space requests every second for about two minutes on each attempt window (121 attempts, then 101 attempts) without a readiness transition.

The platform logs show the Floatdesk task as `FULL_SPACE_MANAGED`, while `DesktopManager` reports `openXrRendering=false, is2DRenderingEnabled=true`. At 23:14:46, `SpatialApiExecutor` reported the app task's `spatialUiControlAllowed=false` and `hasSpatialUIControl=false` while the default environment retained spatial UI capability. Thus the observed failure is before scene recovery and surface allocation: the activity is alive, but Android XR has not restored the app's spatial capabilities. It is distinct from the missing-renderable SIGABRT route above and from the unrelated PID 12188 Filament overflow. No native abort for PID 14910 appears in the retained crash buffer.

Evidence: `.agent-artifacts/crash-reports/gray-screen-20261222-1912Z-main.txt`, `gray-screen-20261222-1912Z-system.txt`, `gray-screen-20261222-wake-history.txt`, `gray-screen-20261222-activity-latest.txt`, and `gray-screen-20261222-crash-buffer.txt`. The process was later paused when another app took focus. The logs establish the stuck readiness stage, but do not yet identify whether the failure is in the XR platform transition or how the existing SceneCore session handles that transition. Preserve this as a separate wake route; do not attribute it to surface retirement or add a native surface workaround without evidence.

### Repeated gray screen and task-level recovery, 23 December 2026

The wearer reported another gray screen, noting that it has happened several times lately. Host time was 22:45–22:50 Europe/Oslo; headset logs show 24 December 01:45–01:50 (+04:00). PID 15324 remained alive and did not crash. After `MainActivity` and the XR session resumed, `scene.spatialCapabilities` remained without `SPATIAL_UI` and `SPATIAL_3D_CONTENT`. `WorkspaceSession` retried Full Space approximately once per second for over four minutes. App telemetry showed zero live surfaces, `rendering=false`, zero image/redraw FPS and no thermal pause.

Android XR kept task 355 in `FULL_SPACE_MANAGED`, but `DesktopManager` reported `spControl=false` and `openXrRendering=false`; `SpatialApiExecutor` reported `spatialUiControlAllowed=false` and no app spatial UI/3D capability even though its `reportedCapabilities` contained them. Task 325 was also present as minimized/closing with two `MainActivity` records. The manifest leaves `MainActivity` at the default standard launch mode. Duplicate task state is a lead, not an established cause.

After preserving the buffers, one process/task restart created task 356 and PID 18212. Within one second the session reported spatial capability available, scene readiness followed, the retained root probe passed, and desktop and pane video started presenting. The new task had `spControl=true` and `spatialUiControlAllowed=true`. This is evidence that a fresh task/process can recover this occurrence, but it does not explain why the old task lost spatial control. A task-reset policy would need to be reviewed separately from native-surface recovery. The wearer has not yet confirmed the headset-visible recovery.

ADB initially had no device, while USB showed the Galaxy XR as Samsung MTP. Restarting the ADB server restored it on USB port `3-5.1`; the persistent capture service had been waiting for ADB since 19:59 host time and was restarted at 22:47:48. The crash reporter matched the old PID 12151 tombstone still in the crash buffer; that generated report is unrelated to this occurrence. There is no new crash report.

Evidence: `.agent-artifacts/crash-reports/gray-screen-20261223-2247-summary.md` and the `gray-screen-20261223-2247-*.txt` captures beside it. Keep this linked to the 22 December capability-stall route, separate from the missing-renderable abort and native surface-allocation routes.

### Repeated crashes during focused desktop use, reported 26 December 2026

The wearer reports many crashes while using window focus with no magnifiers open. No exact count or wearer-side timestamps were supplied. The persistent capture contains one desktop-mesh SIGSEGV that is consistent with this report: PID 28975 aborted on 25 December at 17:58:13.831 headset time (+04:00; 14:58:13.831 Europe/Oslo) in `nSetStereoSurfaceEntityCanvasShapeCustomMesh`, with the app stack passing through `MonitorWarp.applyShape`. In the preceding seconds, `desktop:0` repeatedly submitted curved mesh shapes with `focus_changed=true` and changing cutout hashes. The report has no magnifier pane key; it does include guide and window-drag-preview entries. The timing links the crash to repeated focus-associated desktop shape updates, but does not prove which update triggered the native fault or independently establish the full wearer scenario. Report: `.agent-artifacts/crash-reports/xr-crash-20261225-145814-pid28975.txt`.

PID 14452 produced the same custom-mesh setter SIGSEGV signature at 02:25:25.928 headset time on 25 December (+04:00; 23:25:25.928 Europe/Oslo on 24 December), but its report includes magnifier-related pane keys and does not establish window-focus use. Keep it as a separate recurrence of the signature, not as evidence for the no-magnifier report: `.agent-artifacts/crash-reports/xr-crash-20261225-020348-pid14452.txt`. Two nearby reports have different signatures and too little context to associate with window focus: PID 18564 aborted for a missing renderable, and PID 20401 hit a Filament command-stream overflow. Reports: `.agent-artifacts/crash-reports/xr-crash-20261225-020400-pid18564.txt` and `.agent-artifacts/crash-reports/xr-crash-20261225-020412-pid20401.txt`.

No runtime change is made here. Preserve ordinary-use capture while the refactor is underway; do not attribute the wider set of wearer-reported crashes to the desktop mesh route without matching traces.

### Command-stream overflow while a companion pane was replaced, 30 December 2026

PID 27422 aborted at 06:29:48.597 headset time (03:29:48 Europe/Oslo) with Filament `Backend CommandStream overflow` in `flush`, 134,144 bytes over. The build was the pan and zoom work that was committed as `621fb06`. A pan of the desktop, enlarged to 11.0 units wide, had ended 1.5 seconds before. The desktop then took three curved shapes with changed cutouts between 47.750 and 48.168. At 48.378 the companion pane `shell:12583018` started to replace its canvas (ticket 20, generation 8). Its new video entity was created, sized and parented, and the last journal line is `op=create target=collider grid=6x4` at 48.595, 2 ms before the abort.

This is the known overflow route during surface and collider creation in a replacement. No pan or zoom was held, and no desktop shape was submitted in the last 0.4 seconds. The trace does not show whether the earlier shapes still occupied the command buffer. Report: `.agent-artifacts/crash-reports/xr-crash-20261230-032951-pid27422.txt`.

### Desktop mesh crashes in ordinary use, 30 December 2026

Six crash reports are from this day. One is the overflow above. The other five are the known SIGSEGV in `nSetStereoSurfaceEntityCanvasShapeCustomMesh`, and the app stack of the two examined, PIDs 29878 and 13667, passes through `MonitorWarp.applyShape`. The last, PID 13667, crashed at 14:31:00.318 headset time (11:31:00 Europe/Oslo).

Its journal shows 489 desktop shapes in the last 102 seconds, about five per second, without a view gesture in the log. For PID 29878, which crashed at 07:08:45, the single shapes are logged as well: each has `cutout_changed=true` and `focus_changed=true`. This fits the crash route of repeated mesh uploads. It does not show why the shapes kept changing, nor which upload caused the fault. Reports: `.agent-artifacts/crash-reports/xr-crash-20261230-*.txt`.

PID 546, the build with Hand Mouse on the native ray, crashed on the same route at 18:10:28 headset time after 38 minutes. The last journal line is a curved desktop shape. Report: `.agent-artifacts/crash-reports/xr-crash-20261230-151029-pid546.txt`.

### Cause of the desktop mesh SIGSEGV and the command-stream overflow, 30 December 2026

Two more processes crashed on the desktop mesh route on this day: PID 8395 at 20:31:11 headset time (17:31:11 Europe/Oslo), after 141 minutes and about 10,300 desktop shapes, and PID 14290 at 21:10:10, after 39 minutes and about 10,300 shapes. Reports: `.agent-artifacts/crash-reports/xr-crash-20261230-173114-pid8395.txt` and `xr-crash-20261230-181013-pid14290.txt`.

Both signatures have one cause. SceneCore 1.0.0 runs a Filament engine in the app process, and nothing regularly flushes its command buffer, because the picture is drawn by another process. The buffer (`filament::CircularBuffer`) has 3 MB and a spare part of the same size, followed by a protected page.

- Between 3 and 6 MB, any flush aborts with `Backend CommandStream overflow`. The reports show 3.4 to 5.9 MB in use. Creating a surface or collider is what usually causes that flush.
- Without a flush, the first command past 6 MB is written into the protected page. In ordinary use of a curved desktop this is a shape. The faulting instruction in the library writes a command right after an allocation that is not checked, and the fault addresses lie in the first bytes of a page.

Evidence:

| Observation | Result |
| --- | --- |
| Crashed processes with a complete journal, 28 to 30 December | SIGSEGV after about 9,100 to 15,500 desktop shapes, whether that took 31 or 141 minutes |
| Buffer of the running app, PID 21935, read three times 26 seconds apart | Filled to 2,111,136, then 2,184,088, then 2,257,048 bytes, at about 4.7 shapes per second. Never emptied |
| The same app with a flush every 2 seconds, PID 23652, read 14 times in 36 seconds at the same rate of shapes | 0 to 5,472 bytes waiting. The start of the queue follows its end. No flush took 8 ms or longer |
| The same process after 18 minutes | At 3 MB the queue went back to the beginning of the buffer, as intended |
| The next build, PID 26196, in ordinary use | 54 minutes and about 14,500 desktop shapes without a crash. It ended because a new build was installed |
| All five builds with the flush up to 31 December, among them PID 32442 with 165 minutes and about 11,200 shapes | 278 minutes and about 41,500 shapes without a crash. The last three crashes before the flush each came after about 10,330 shapes |

PID 9991 has only 0.4 minutes of journal, but its report gives an uptime of 1,838 seconds, which fits. The unknown-material aborts are a different problem.

### Five unknown-material aborts and an X server crash during the ring and ray recording, 30 December 2026

The build added temporary log lines for the fingers and the native rays to the pan and zoom work. They have been removed since. In 19 minutes five processes aborted with SplitEngine `unknown material instance id` on `imp_bg_wk`: PIDs 23724 (16:41:24 headset time), 24960 (16:42:22), 25236 (16:55:43), 27332 (16:56:20) and 27727 (17:00:27).

- 23724 aborted while the panes were rebuilt after the host session had restarted, and 24960 about 1.3 seconds after the desktop collider was attached at startup.
- The other three aborted while a panel popup was replaced. The clock's small popup `shell:6291562` and its calendar `shell:6291570` took turns in one pane slot, so surfaces were created and retired within a fraction of a second. 25236 aborted 19 ms after `op=create target=video` for the calendar. 27332 aborted 65 ms after the small popup that followed the calendar had gone again. In 27727 the popup `shell:6291544` was presented and gone 86 ms later, and the abort came 0.27 seconds after that.

This is the known open route. Popups now keep their slot and get a pane only after they have been there for a moment, which removes the replacements that nobody could see. It is not shown that this prevents the abort. Whether the added logging made it more frequent is not known. Reports: `.agent-artifacts/crash-reports/xr-crash-20261230-134125-pid23724.txt` to `xr-crash-20261230-140028-pid27727.txt`.

PID 28348 of the same build aborted in the same way at 17:24:02.383 headset time, after the recording. The clock popup `shell:6291562` had been presented 0.39 seconds before, and its ticket had settled. The last journal line is a desktop shape with changed cutouts (`cutouts=3->4`), 16 ms before the abort. This popup was not a short-lived one, so holding popups back may not prevent this case. Report: `.agent-artifacts/crash-reports/xr-crash-20261230-142403-pid28348.txt`.

The logout at 13:40:24 Europe/Oslo was a segmentation fault of the X server (xserver-xorg-core 2:21.1.22-1ubuntu1.3), not of Floatdesk. The backtrace ends in the modesetting driver, in the function that moves the cursor image of an output. It read the hotspot of a cursor whose data pointer was invalid (fault address 0x28). Floatdesk had processed a remote click 20 ms earlier and was moving the pointer. Hand Mouse is the likely trigger, and the host log fits that. All times are Europe/Oslo:

```text
13:40:22.995  Physical cursor owner changed owner="fed43dae-…" root_x=3994 root_y=290 hand_driven=true
13:40:24.578  remote click processed sequence=1 button=1 elapsed_us=14322
13:40:25.097  hand pointer move failed error=X11: The X11 server closed the connection
```

The host moves the pointer with `WarpPointer` and presses buttons with XTest (`platform/x11/link.rs`). The end of the X server log:

```text
2: modesetting_drv.so (?+0x0) [0x725a56f4caf9]
3: modesetting_drv.so (?+0x0) [0x725a56f4ddc4]
4: Xorg (mieqProcessInputEvents+0x17d)
5: Xorg (ProcessInputEvents+0x20)
Segmentation fault at address 0x28
```

So the server crashed while it processed queued input. The addresses resolve to `drmmode_sprite_do_set_cursor`, called from `drmmode_sprite_move_cursor`. It read the hotspot through a cursor that had been freed.

The cause is a bug in the driver. It remembers the software cursor per input device, while the rest of the server does so per master pointer. When a button that was pressed through XTest is released, the cursor under the pointer is stored for the XTest device. `WarpPointer` moves through that device as well. If the application then replaces its cursor, only the record of the master pointer is updated, and the next `WarpPointer` reads the freed one. Upstream fixed it in commit `e19e86c2` ("modesetting: save cursor in master's sprite_priv instead of slave's"), which is part of 26.1.

It was reproduced on 30 December 2026 in a virtual machine with the same kernel and the same driver file. The script sends the calls of Hand Mouse to windows that select XI2 button events and replace their cursor after a release.

| Driver and input | Result |
| --- | --- |
| Ubuntu's driver, XTest button | The server died in the first drag in 10 of 10 runs. In the five stacks that were read, the two driver frames end in `af9` and `dc4`, as here |
| Ubuntu's driver, page flipping off | 100 drags without a crash |
| Ubuntu's driver, button from a virtual mouse | 240 drags without a crash |
| Driver with the upstream fix, XTest button | 600 drags without a crash, 400 of them with the finished package |

This shows that Hand Mouse can cause exactly this crash. That it did so here follows from the same stack and the click just before, not from a trace of the cursor itself. The script, the patch and the patched Ubuntu packages (`2:21.1.22-1ubuntu1.3+cursorfix1`) are in `.agent-artifacts/xorg-cursor-crash/`. Saved logs: `.agent-artifacts/crash-reports/xorg-crash-20261230-134024-full.log` is the whole X server log, and `xorg-crash-20261230-134024-context.log` beside it has its end with the host log from 13:38:00. The host has used a virtual mouse instead of XTest and warps since. The follow-up is in the [open issues](../open-issues.md#crashes-and-wake).

## Unknown material after Reconnect, 31 December 2026

PID 7818 aborted at 05:10:42.880 headset time in SplitEngine on `imp_bg_wk` with unknown material instance 20120. The wearer had pressed Reconnect about 1.3 seconds earlier because the window patch was missing after a restart of the host. The process had survived that restart five minutes before.

Reconnect detached the producers of the desktop, the reference, a magnifier and two shell panels within 60 ms. Ticket 25 retired the curved desktop canvas, ticket 26 brought back the reference, and ticket 27 was to create the new desktop. The abort came during that sequence. This is the open unknown-material abort, not the fixed crash of the curved desktop. The trace does not name the surface that the material belonged to. Report: `.agent-artifacts/crash-reports/xr-crash-20261231-021045-pid7818.txt`.

The stack shows that the abort only reported an earlier failure, as described in the [crash routes](../xr-crash-routes.md#aborts-that-report-an-older-failure). The desktop's shape 2 ms before it is therefore not shown to be the cause.

## Cause of the gray screen, 1 January 2027

The wearer reported a gray screen again and suspected installations during sleep. PID 9084 was started right after an installation at 23:30:06 headset time on 31 December, while the headset slept. Android paused its activity 20 ms after the first resume, and the session was first observed with `resumed=false spatial=false`. At 01:30:35 the headset was awake and the activity resumed. The app asked for Full Space every second and never received the spatial capabilities. The wearer removed the task, and PID 10896, started at 01:30:47, was ready within 1.5 seconds.

All wake histories that were kept show the same split. Every start whose session was first observed as not resumed stayed gray: PIDs 25023, 25257, 14654 and 14910 on 22 December, 15324 on 23 December, 10764 on 30 December, and 12822 and 9084 on 31 December. Every start whose session was first observed as resumed became ready. The duplicate task of 23 December was therefore not the cause. Why Android XR does not give such an activity its capabilities later is not known.

`MainActivity` now ends its task when it is created while the headset is not interactive.

## Unknown material with a third-level menu, 1 January 2027

PID 16965 aborted at 02:39:02.982 headset time in SplitEngine on `imp_bg_wk` with unknown material instance 4782, 8.5 minutes after its start. The wearer had opened the third level of a menu in Brave, which two magnifiers showed. It is the first abort with an `op=rejected` line.

| Time in the journal (ms) | Event |
| --- | --- |
| 313519143 | New video surface for the menu in the first magnifier (ticket 20). It presented without trouble |
| 313519742 | New video surface for the same menu in the second magnifier (ticket 21) |
| 313519816 | Last healthy answer of the renderer, with the texture size of that surface |
| 313519884 to 313519937 | Parent, new collider, producer, first picture, shown |
| 313520177 to 313520195 | The menu closed. Both producers were detached and both surfaces hidden |
| 313520290 | `op=rejected`: unknown material instance 4782. The desktop's shape was held back |
| 313520581 to 313520588 | The next menu reused the first surface: parent, collider transforms, producer |
| about 313520598 | Abort |

The ID was one of the newest of the process, which fits either of the two new surfaces. The trace does not show which change named it. No shape was submitted after the rejection, so holding back shapes alone does not prevent the abort. Report: `.agent-artifacts/crash-reports/xr-crash-20261231-233906-pid16965.txt`.

## Unknown material with the third level of a panel menu, 1 January 2027

PID 19634 aborted 1.13 seconds after the renderer's rejection, which the journal has at 315437287 ms (03:11:00.802 headset time). The wearer had opened the third level of the Mountlet icon's menu. Its popup `shell:6294628` had just received a surface of its own. The unknown material instance was 2376, and the last healthy answer was 1014 ms old. Report: `.agent-artifacts/crash-reports/xr-crash-20270101-001103-pid19634.txt`.

This and the previous incident led to a comparison of all journals that were kept, see [when the renderer rejects](../xr-crash-routes.md#when-the-renderer-rejects). Afterwards all levels of a menu got one shared surface that is created soon after the start.

## A cluster of rejected starts, 1 January 2027

From 18:17 headset time the renderer rejected about half of all starts of the client, between 2.5 and 15 seconds after the start. The first six were PID 5859, 6391, 6848, 7174, 7658 and 8015, with unknown material instances between 70 and 133. In each of these a pane had created its touch layer 84 to 213 ms before. In PID 5859 and 6391 the desktop's video was also resized during that time.

The build of 18:17 had four speed-ups in the frame loops and was blamed first. Later the same evening test builds were started in turn. With only the change to hiding the flat desktop 2 of 6 starts were rejected, with only the other speed-ups 3 of 6, and without any of them 2 of 3. The speed-ups are therefore not the cause. The headset had been up for 4.3 days. `dumpsys spf_renderbridge` showed 122 sessions in total and 4 open ones, 199,276 failed registrations, which are the questions of `RendererCheck`, and a buffer count of -199,057 for the same reason. See [when the renderer rejects](../xr-crash-routes.md#when-the-renderer-rejects).
