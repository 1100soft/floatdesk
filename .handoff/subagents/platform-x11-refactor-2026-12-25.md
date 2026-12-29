# Platform X11 refactor — handoff

**Date:** 2026-12-25  
**Working copy:** `/home/eh930/.cache/fdwork/platform` (branch `main`, HEAD `1a8adcd`, tag `base`)  
**Area:** `crates/host/src/platform/**`  
**Live tree (do not touch):** `/home/eh930/project/apps/floatdesk`  
**Brief:** `/home/eh930/.cache/fdwork/BRIEF.md`  
**This report:** context transfer only. The original refactor is unfinished.

Distinguish throughout:

- **Verified:** shown by a command, a failing test, or a file read.
- **Hypothesis:** reasoned from the code, not yet shown by a test.
- **Completed:** files exist in the working tree.
- **Intended:** planned, not implemented.

---

## 1. Original assignment and scope

Refactor `crates/host/src/platform/**` in the `platform` copy so a human can understand, navigate, modify and debug it, while keeping behavior the same except for confirmed bug fixes.

Named problems:

- `x11/windows.rs` (3047 lines): split into a `windows/` directory by responsibility (catalogue, companion grouping, window actions, capture atlas logic, tests). Keep one ordered grouping pass (`WindowGroupingSnapshot::apply`), one pure link function with its own test per exception, and explicit transient ownership winning.
- `FAR_CHILD_GAP` must stay equal to `FarChildGap` in the Kotlin client `net/WorkspaceInfo.kt`. Say so in a comment at the constant.
- `monitor_pool.rs` (1346) and `capture.rs` (1279): split where responsibilities differ and break up long functions.
- Shared X11 helpers: one implementation of property reading, atom interning and error conversion where that is clearer.
- Look for real bugs: leaked X resources (pixmaps, damage objects, shared memory segments), unchecked arithmetic on window geometry, X errors for windows that disappear mid-request, unbounded loops, stale caches.

Hard constraints from the brief and the original prompt:

- Edit only the `platform` copy. Never touch `~/project/apps/floatdesk`.
- Do not edit `docs/`, `AGENTS.md` or `README.md`. Report what they should say.
- Never use `adb`. Never start the host binary against the real display. Never run `scripts/verify.py --group integration`. Never create or remove displays. `cargo test` is safe.
- Never stop processes by name. Only stop PIDs you started.
- Run commands outside the sandbox (`required_permissions: ["all"]`).
- Keep every public path and signature that session code uses. Another agent is restructuring `/home/eh930/.cache/fdwork/session` at the same time.
- Preserve grouping exceptions and their tests: Thunderbird Compose, Brave popups, Bitwarden popout, Blender, VRoid dropdown.
- Preserve: never create or remove XInput master devices; paced follow-up frame after an isolated change; lowest advertised positive refresh including sub-Hz; monitor-layout notifications; output identity by connector name.
- Behavior stays the same apart from confirmed bug fixes: threads, lock order, log text that `scripts/` parses, wire format, saved JSON keys.
- No new dependencies. Do not restore removed features. Do not retune. Do not weaken checks.
- Files under about 600 lines and functions under about 80, cohesion first. No one-line wrappers, new layers, single-implementation interfaces or generic utility files.
- Document every substantive file, function, type and non-obvious field. No history words, no mention of this task, no stability-plan numbers.
- Fix confirmed bugs at the root cause with a regression test. Suspicions go in the report with file and line.
- Finish: `cargo fmt --all` leaves no changes; `cargo test --offline --workspace` and `cargo clippy --offline --workspace --all-targets -- -D warnings` pass; related checks pass. Read the full diff once.
- Final report at most 700 words.

---

## 2. Exact interruption point

Two interruptions happened.

1. **First interruption (usage limit):** after reading, baselining, proving bugs on original code, and writing three new files that are **not yet wired into `x11/mod.rs`**. The last tool call of that turn was a `Shell` that started writing the `windows/` module and was interrupted before it completed. `windows.rs` is still the original 3047-line file. `x11/mod.rs` is still the original 354-line file.

2. **Second interruption:** a later turn was asked only to write this handoff. That turn inspected the working copy and was interrupted before the report file was written. The user then said "Continue." This file is that report.

**Working tree at report time (verified by `git status`):**

```
 M crates/host/src/platform/mod.rs
?? crates/host/src/platform/x11/layout_notice.rs
?? crates/host/src/platform/x11/link.rs
?? crates/host/src/platform/x11/mouse.rs
```

Everything else under `crates/host/src/platform/` is byte-identical to `/tmp/fdplatform/orig/` (backup of the original area) and to commit `1a8adcd`.

**The crate does not compile as a finished split.** The new files are unused because `x11/mod.rs` still defines `X11Link`, `X11Mouse`, `FrameBuffer`, `PixelFormat`, `state_dir`, `notify_layout_clients` and the pointer/notification tests inline. Wiring the new files without deleting the old definitions would duplicate symbols. Leaving the new files unwired means they are dead until `mod.rs` is updated.

---

## 3. Files, functions and components investigated

### Area files (original line counts, verified)

| Path | Lines | Role |
|---|---|---|
| `platform/mod.rs` | 2 originally, now 6 | crate module root |
| `platform/touchpad.rs` | 250 | uinput protocol-B virtual touchpad |
| `platform/x11/mod.rs` | 354 | `X11Link`, `X11Mouse`, `state_dir`, `notify_layout_clients`, tests |
| `platform/x11/windows.rs` | 3047 | catalogue, grouping, companions, actions, observers, tests |
| `platform/x11/capture.rs` | 1279 | MIT-SHM capture, Render scaling, atlas, damage |
| `platform/x11/monitor_pool.rs` | 1346 | xrandr parse, layout, Plasma, apply, drop |
| `platform/x11/monitor_pool/power.rs` | 213 | persisted disable/restore of virtual screens |
| `platform/x11/display.rs` | 430 | RandR 1.5 logical monitors, framebuffer snapshot |
| `platform/x11/arrange.rs` | 252 | position-only RandR transaction |
| `platform/x11/monitor_watch.rs` | 182 | persistent RandR observation |
| `platform/x11/cursor.rs` | 252 | XFixes cursor + XI2 raw motion |
| `platform/x11/typing.rs` | 289 | XI2 raw keys, labels |
| `platform/x11/doctor.rs` | 160 | read-only environment report |

### Callers and checks read

- `crates/host/src/session.rs`, `session/streaming.rs`, `session/window.rs`, `session/cursor.rs`, `main.rs` in the platform copy.
- Concurrent session copy `/home/eh930/.cache/fdwork/session` (dirty, restructured). Public uses there include `platform::x11::windows::{self, FocusWindow}`, `X11Capture`, `X11Link`, `X11Mouse`, `X11Cursor`, `X11Display`, `notify_layout_clients`, `monitor_pool::{desktop_rect, stream_size, MonitorPool}`, `monitor_watch::MonitorWatch`, `typing`, `touchpad::VirtualTouchpad`, `doctor_report`, `set_virtual_screens_disabled`.
- `crates/host/src/error.rs` (identical in platform and session copies). `Error::x11` exists. `From` impls for x11rb errors are **not** in `error.rs`.
- `crates/host/src/core` traits: `CaptureBackend`, `DisplayBackend`, `CursorBackend`, `MonitorRect`.
- `scripts/check-mouse-x11.py` uses `--exact platform::x11::pointer_device_tests::buttons_drag_timeout_and_drop_release`. That path must stay valid. Environment guard `FLOATDESK_INPUT_TEST_DISPLAY=1`.
- `scripts/check-gaze-focus.py` runs ignored tests filtered by substring `private_kwin` (25 s timeout).
- `scripts/check-virtual-screen-power.py` fakes `xrandr` and `kscreen-doctor`, reads `state/floatdesk/virtual-screens.json`. Keep command formats and order.
- `client/android-xr/checks/README.md` names `capture_cadence_read_only`, `platform::touchpad::tests::creates_classified_touchpad_without_emitting_touches` (`--exact`), `benchmark_full_vs_scaled_readback`, `server_downscale_keeps_crop_and_child_pixels`, `catalogue_and_activation_private_x11`, `unchanged_framebuffer_still_notifies_layout_consumers`.
- Protocol `KIND_MONITOR_COMMAND` in this copy accepts `p[4] > 4` as invalid (`crates/protocol/src/control.rs` around line 539). Session JSON path in `session.rs` accepts `action > 7` as invalid. Session copy `session/display.rs` names actions 0..=7 (`REFRESH`..`LAST_ACTION`). Public `MonitorPool::apply(action: u8, ...)` must keep accepting the same values.
- `FAR_CHILD_GAP = 0.1` in `windows.rs` line 609. Client `FarChildGap = .1f` at `client/android-xr/app/src/main/java/dev/floatdesk/client/net/WorkspaceInfo.kt` line 23.
- `AGENTS.md` lines 121–122 name grouping exceptions as Thunderbird, Brave and Blender only, and point at `platform/x11/windows.rs`.
- Baseline test list: `/tmp/platform-tests-before.txt` (72 tests listed; file is 74 lines including header).

### Public paths that must keep working

`platform::x11::{X11Capture, X11Cursor, X11Display, X11Link, X11Mouse, doctor_report, notify_layout_clients}`

`X11Link` pub fields: `conn, screen, root, root_depth`. Methods: `open`, `move_pointer`, `mouse_button`, `geometry`, `pixel_format`, `roundtrip`.

`X11Display::{open, link, list_monitors, outputs}` plus `DisplayBackend`.

`platform::x11::windows::{catalogue, observed_catalogue, observed_system_catalogue, system_revision, activate, focus_without_raise, raise_owned_popup, window_action, owned_popup, window_popups, window_frame_bounds, detach_far_popups, capture_bounds, occluders, FocusWindow, WindowCaptureBounds}`. Within platform and tests: `system_catalogue`, `window_capture_target`, `FAR_CHILD_GAP`.

`FocusWindow` serialization: fields `id,x,y,width,height,panel`; `transient_for`, `modal`, `detached` skipped when empty.

`platform::x11::monitor_pool::{desktop_rect, stream_size, MonitorPool, set_virtual_screens_disabled}`. `MonitorPool::{new, observer, sources, identity, capacity, workspace_info, owned_mask, apply_arrangement, apply}`. Within platform: `query`, `virtual_name`, `Output`, `parse_outputs`, `output_role`.

`MonitorWatch::{open, sources}`, `typing::{start, age_ms, window_id, key_label}`, `VirtualTouchpad::{open, syspath, update, release, expire}`.

`X11Capture`: `open`, `open_scaled`, `workspace`, `window`, `atlas_padded`, `atlas_layers`, `pixel_size`, `connection_fd`, `note_cursor`, `CaptureBackend::poll`. Tuple types of atlas tiles must stay.

---

## 4. Architectural findings and dependencies

**Verified from code and x11rb behavior:**

- x11rb void cookies: dropping a `VoidCookie` sends its error to the connection event queue (`DiscardMode::DiscardReply`). `X11Link::roundtrip()` is `GetInputFocus` + reply, so it never sees errors from earlier void requests. Only `.check()` does.
- Missing extensions: calling an extension the server lacks fails at send time with `UnsupportedExtension`. `send.map_err(..)?` returns before any `.reply()` fallback.
- XDamage `NON_EMPTY`: one notification when the region goes from empty to non-empty, then silence until the region is subtracted.
- `impl From` for crate-local `Error`: `ConnectionError`, `ReplyError`, `ReplyOrIdError` and `ConnectError` can be converted inside platform code via `Error::x11`, so `?` can replace `.map_err(Error::x11)?` without editing `error.rs`. Messages stay the same.
- Each `X11Capture` opens its own connection. Pixmaps, pictures, damage objects and the SHM attach of that connection are freed when the connection closes. The client-side `shmat` mapping is not.
- `floatdesk-live.service` runs from the live tree. Do not replace that binary or restart the service.
- `floatdesk` is a binary crate (`crates/host/Cargo.toml` name `floatdesk`). Test binaries land under `target/debug/build/floatdesk/*/out/floatdesk-*`, not `target/debug/deps/`.

**Load-bearing rules:** never create or remove XInput master devices; keep the paced follow-up frame (session code); lowest advertised positive refresh including sub-Hz; monitor-layout notifications; output identity by connector name.

**Grouping (must preserve exactly):**

- `WindowGroupingSnapshot::apply` chains Thunderbird, then Brave, then Blender, and uses `transient_for.get_or_insert(owner)` so explicit X11 ownership wins.
- Pure link functions, each with its own test: `thunderbird_compose_links`, `brave_extension_links` (includes Bitwarden anchor: 15 px inside the sender's right edge, 90 px below its top, ±32 px), `blender_secondary_links`, `vroid_dropdown_parent`.
- VRoid grouping is **not** in `WindowGroupingSnapshot`. It lives in `window_popups` because the dropdown is an uncatalogued override-redirect window. Preserve that split.

**Display action codes (session and protocol):** 0 refresh, 1 add, 2 remove, 3 resize, 4 move, 5 arrangement, 6 disable, 7 restore. `MonitorPool::apply` handles 1–4 and 6–7. Action 5 goes through `apply_arrangement`. Action 0 is handled by session, not by `apply`.

---

## 5. Bugs, regressions and inconsistencies

### Confirmed on original code (verified by temporary tests on a private Xvfb)

Reproduction was done in a scratch clone `/tmp/fdplatform/base`, **not** in the working copy. Temporary tests were appended to that clone only. The working copy's `windows.rs` and `capture.rs` are still original.

Runner: `python3 /tmp/fdplatform/xrun.py [--kwin] [--screen 5120x4800x24] [--no-ext DAMAGE] -- <cmd...>`. It starts a throwaway Xvfb, sets private config/runtime/state dirs, `FLOATDESK_SYNTHETIC_DISPLAY=1` and `FLOATDESK_INPUT_TEST_DISPLAY=1`, and stops only processes it started. Never uses display `:0`.

Test binary used: `/tmp/fdplatform/target/debug/build/floatdesk/68ef45313fc8365f/out/floatdesk-68ef45313fc8365f` with `CARGO_TARGET_DIR=/tmp/fdplatform/target`.

| Bug | Evidence | Original location |
|---|---|---|
| XDamage miss freezes a sub-rect capture | `repro_damage_outside` panicked at `capture.rs:1299` with `outside is ignored` — wait, the first assertion that failed was `"outside is ignored"`. Read carefully. | `capture.rs` `drain_damage` / `event_hits_rect` lines 585–612; `subtract_damage` lines 631–643 |
| `roundtrip()` hides void-request errors | `repro_roundtrip_hides_errors` printed `roundtrip=Ok(())` and `check=Err(... SetScreenSize ...)`, then failed `assert!(hidden.is_err())` | `display.rs` `create_virtual` lines 235–239 and 276–289; `restore` lines 327–337; `capture.rs` `shm_attach` lines 201–207 and `damage_create` lines 222–227 |
| Missing DAMAGE extension aborts capture open and doctor | On `--no-ext DAMAGE`, both `repro_no_damage_ext` and `repro_doctor` failed with `X11("Unsupported extension")` | `capture.rs` lines 211–217; `doctor.rs` lines 76–115 (`map_err(Error::x11)?` before `.reply()`) |

**Damage-test interpretation (verified from the panic message):** the temporary test asserted that damage outside the captured rect is ignored (`"outside is ignored"`). That assertion **failed**, meaning the original code did **not** ignore the outside damage in that run — OR the first inside poll already failed. The panic was:

```
thread '...' panicked at crates/host/src/platform/x11/capture.rs:1299:9:
outside is ignored
```

Line 1299 was inside the appended `repro` module, not original capture.rs. The assertion `assert!(c.poll(...).is_none(), "outside is ignored")` failed, so `poll` returned `Some` after drawing at `(0,0)` while the capture rect was `(400,200,128,96)`. That means the original code treated outside damage as a hit, or the capture was dirty for another reason (cursor? first-frame?). **This reproduction is not clean.** The planned bug (NON_EMPTY miss: first damage outside the rect is ignored and never subtracted, so later damage inside sends no event) was **not** demonstrated by this particular assertion. Re-run a corrected test that:

1. Forces a frame and drains.
2. Draws inside and confirms a frame.
3. Draws outside and polls until idle.
4. Draws inside again **without** `force` and **without** `note_cursor`, and asserts a frame arrives.

If step 4 fails on original code, the freeze is confirmed. If step 3 already returns a frame, `event_hits_rect` may be wrong in the other direction, or Xvfb reports a full-screen damage area. Check `notify.area` before concluding.

**Roundtrip bug: verified.** A rejected `randr_set_screen_size` returns `Ok` from `roundtrip()` and `Err` from `.check()`.

**Missing DAMAGE: verified.** Capture open and `doctor_report()` both fail with `Unsupported extension` when DAMAGE is disabled.

### Confirmed by a modified existing test on the scratch clone (verified, but the test was altered)

`vroid_dropdown_is_discovered_under_its_dialog` was edited in `/tmp/fdplatform/base` to destroy a catalogue row and then call `window_popups`. It failed with `vanished catalogue row hid the dropdown`.

Cause in original `windows.rs`:

- `window_popups` lines 806–817 walk `observed_catalogue()` rows and call `belongs_to_client`, which calls `parent_of`, which calls `values(...)?`.
- If a catalogue row's window has been destroyed, `get_property` fails, `belongs_to_client` returns `Err`, and the whole candidate item is dropped by `if let Ok(Some(window)) = item`.
- The VRoid dropdown is then missing even though its dialog still exists.

This is a real X-error-on-vanished-window bug. The reproduction mutated an existing test rather than adding a separate one. A dedicated regression test should be written. Do not leave the VRoid test permanently altered unless the extra case belongs there.

### Confirmed by reading, not yet shown by a dedicated test

These were identified from the original source. Treat as **strong hypotheses** until a test or a second read confirms them. The brief says fix only confirmed bugs.

5. **Leaked shared-memory mapping** if `X11Capture` open fails between `shmat` and constructing `Self` (`generate_id`, attach send, damage query). `capture.rs` lines 189–228. `Drop` never runs. Intended fix: RAII segment that `shmdt`s on drop. Other X resources die with the connection.

6. **`client_geometry_from_presented` overflow.** `windows.rs` lines 119–126: `left + right + top + bottom` is `u32` addition (debug panic, release wrap). `left as i32` is negative when `left > i32::MAX`. `window_frame_bounds` already uses `i64` for the same extents (lines 84–102). Existing test `presented_frame_geometry_round_trips_to_client_moveresize` does not cover garbage extents.

7. **Stale shell snapshot after observer reconnect.** `start_system_observer` lines 1159 and 1202–1218: `rows` is per connection and starts empty. After reconnect, if `system_catalogue()` returns the same empty/old list that `rows` starts as... actually `rows` starts as `Vec::new()`. If the new connection finds no shell windows, `next != rows` is `[] != []` = false, so the **published** snapshot is left unchanged even if it still holds rows from the previous connection. Fix idea: compare against the published snapshot, without an extra revision bump at start.

8. **Empty `XDG_STATE_HOME`.** `power.rs` `state_path` lines 18–23 uses `var_os("XDG_STATE_HOME").map(PathBuf::from)`, so an empty value becomes a relative path. `x11::state_dir()` in `mod.rs` treats empty as unset. Intended: one pure `state_dir_from(xdg, home) -> Option<PathBuf>` with a test. `state_dir()` keeps its `"."` fallback; power keeps `"No user state directory"`.

9. **`shm_attach` / `damage_create` failure detection** is the same roundtrip flaw. If attach fails, open can still succeed and the first grab fails later. Damage create failure currently sets `damage_ok = false` only if `roundtrip()` fails, which it will not.

### Suspected only — report, do not change unless newly confirmed

- `MonitorPool::apply` action 3 (resize): after a successful resize, `self.owned.insert(output.name)` (`monitor_pool.rs` around 1073–1075 and the xrandr path around 1134). The candidate for action 3 is filtered by `self.owned.contains(n)` (lines 952–956), so a resize of an unowned output should not be selected... **re-read before reporting.** The earlier note said action 3 inserts a pre-existing virtual output into `owned`, so `Drop` later disables an output the host did not add. The candidate filter requires `self.owned.contains(n)`, which would contradict that. Re-read `apply` before listing this as a suspicion. If the filter is real, the suspicion may be wrong.
- `typing.rs` lines 128–132 negotiate XI 2.0, which withholds raw events during other clients' grabs. `cursor.rs` uses 2.2 for that reason. Raising typing to 2.2 could expose keys typed into a screen locker's grab as headset labels. Owner decision.
- Typing thread exits on a connection error (`typing.rs` around line 206) while `start()` keeps returning true (`WATCH` is `OnceLock<bool>`).
- `observed_catalogue` lines 1248–1253 publish `(false, [])` on one transient `catalogue()` failure (`unwrap_or_default`) and open a new X connection every 500 ms.
- `window_action` can block its caller for several 1 s `gdbus` calls (`run_kwin_script`).
- `desktop_limits` (`monitor_pool.rs` lines 86–102) caches its fallback `(32767, 32767)` permanently in a `OnceLock` if the first query fails.

### New-file inconsistencies introduced by the unfinished split (verified)

These are in the uncommitted new files, not in original behavior, because the new files are not compiled into the crate yet.

- `link.rs` `move_pointer` and `mouse_button` no longer call `conn.flush()`. Original `mod.rs` lines 53 and 67 flush after `.check()`. Callers that need the request to reach the server before the next step may observe a delay or a lost event. Restore the flush when wiring, or confirm x11rb flushes on the next request. **Do not change observable pointer behavior.**
- `layout_notice.rs` test calls `crate::platform::x11::test_windows::private_display()`, which does not exist. Original test asserted `FLOATDESK_SYNTHETIC_DISPLAY=1` inline and used `X11Link::open()`.
- `layout_notice.rs` `notify_layout_clients` no longer calls `flush()` after `send_event`. Original `mod.rs` lines 300–305 flush.
- `mouse.rs` is a straight move of `X11Mouse` with named constants `LEFT_BUTTON` and `HOLD_LEASE`. Behavior of the methods matches the original, including the log strings `atomic click ignored while left drag held` and `could not release timed-out drag`.
- `link.rs` adds helpers `atom`, `property_values`, `property_value`, `property_bytes`, `root_screen`, and `From` impls. `property_values` uses `MAX_PROPERTY_VALUES = 4096`, matching original `windows.rs` `values()`. Original `window_popups` reads WM_CLASS with length 128, catalogue with 64, and some properties with other lengths. A shared helper must not silently change those read lengths if a caller depends on them. Prefer keeping the length as a parameter.
- `platform/mod.rs` gained a module doc comment. Harmless, but the split is incomplete.

---

## 6. Proposed solutions and rationale

### Intended structure (adjust for cohesion; not implemented)

- `x11/mod.rs`: declarations, re-exports, `state_dir`. Keep `pub use` so session paths stay valid.
- `x11/link.rs`: `X11Link`, `FrameBuffer`, `PixelFormat`, error `From` impls, atom/property helpers. **Already written, not wired.**
- `x11/mouse.rs`: `X11Mouse`. **Already written, not wired.** Keep test module path `platform::x11::pointer_device_tests::buttons_drag_timeout_and_drop_release` — either leave that test in `mod.rs` or re-export the module under the same name.
- `x11/layout_notice.rs`: `notify_layout_clients`. **Already written, not wired.** Test name `unchanged_framebuffer_still_notifies_layout_consumers` must remain findable; the original path is `platform::x11::notification_checks::...`. README names the test, not the module path. Prefer keeping the original module path if a script uses `--exact`.
- `x11/windows/` directory:
  - `mod.rs`: `FocusWindow`, re-exports of every public windows function.
  - catalogue
  - grouping: snapshot plus Thunderbird/Brave/Bitwarden/Blender/VRoid link functions with tests
  - frame bounds
  - companions: `window_popups`, `owned_popup`, far children, `capture_bounds`, `FAR_CHILD_GAP` with the Kotlin equality comment
  - shell/system catalogue and observers
  - actions: activate, focus, `window_action`, raise
  - KWin script
  - occluders
  - tests, with shared test-window helpers
- `x11/capture/`: capture, shared memory, render target, window capture, atlas, tests.
- `x11/monitor_pool/`: outputs/xrandr parsing, layout, Plasma/kscreen, status JSON, power, tests. `monitor_pool.rs` is currently a file plus `monitor_pool/power.rs`. Turning the file into `monitor_pool/mod.rs` is the usual Rust layout; keep `platform::x11::monitor_pool::...` paths.

### Bug-fix plans (intended)

1. Replace `roundtrip()` error checks with `.check()` on `randr_set_screen_size`, `randr_set_monitor`, `shm_attach`, `damage_create`. Keep `roundtrip()` only as a wait.
2. Damage miss: on a notification whose area misses the capture rect, do **not** ignore it and do **not** blindly subtract (that can lose damage inside the rect). Subtract into an XFixes region, fetch the region, and test intersection with the capture rect. Needs `xfixes_query_version` on the capture connection. Skip when damage id is 0. Re-prove the bug first; the temporary test was inconclusive.
3. Missing extension: treat send-time `UnsupportedExtension` as "unavailable". Capture sets `damage_ok = false` and continues. Doctor prints the existing `unavailable` lines and sets `ok = false` instead of returning `Err`. Test with `--no-ext DAMAGE`.
4. SHM mapping: RAII guard created immediately after successful `shmat`, dropped on every open failure path.
5. `client_geometry_from_presented`: saturating / `i64` arithmetic; test with garbage extents such as `[u32::MAX, 1, 0, 0]`.
6. `window_popups`: a vanished catalogue row must not abort discovery of a live dropdown. Skip the dead row. Regression test on private Xvfb.
7. Shell observer: publish when the new catalogue differs from the published snapshot.
8. State directory: shared pure function; empty `XDG_STATE_HOME` is unset.

### Cleanups identified (intended, behavior-preserving)

- `display.rs`: remove dead `_randr_module` and its import (lines 426–430).
- `capture.rs` `poll`: second `if !self.dirty && !force` (lines 660–662) is redundant after the earlier return.
- `monitor_pool.rs`: `MIN_INTERACTIVE_REFRESH_HZ = 0.0` can be a plain `> 0.0` test. Keep the comment that the lowest advertised positive rate is honored, including sub-Hz.
- `windows.rs`: `window_capture_target` and `catalogue` fetch geometry and position twice; `catalogue` reads WM_CLASS twice. Share a client-bounds helper only if the second read is not load-bearing (frame bounds can change between reads — check before collapsing).
- `capture.rs`: Render transform is written twice and is identical at gutter 0; share one function.
- Name display action codes, evdev codes in `touchpad.rs`, keysyms in `typing.rs`, EWMH flags in `window_action`. Keep public `u8` signatures. Protocol in this copy rejects monitor-command actions `> 4`; session JSON accepts up to 7. Do not start rejecting values the current host accepts.
- `arrange.rs` `set(link, row, off, restore)`: replace the two booleans with an explicit position and scanout flag, keeping request order.

### Documentation the integrator should apply (do not edit docs)

- `AGENTS.md`, `docs/architect-handoff.md` and `docs/stability-plan.md` refer to `platform/x11/windows.rs`, which should become a directory.
- `AGENTS.md` lists grouping exceptions as Thunderbird, Brave and Blender only. The code also groups the VRoid dropdown and the Bitwarden popout.
- `AGENTS.md` line 122 says `FAR_CHILD_GAP` lives in host `windows.rs`. After the split it will live in the companions file; the comment at the constant must still say it equals client `FarChildGap`.

---

## 7. Changes already implemented

**Completed in the working tree, unverified by compile:**

- `crates/host/src/platform/mod.rs`: added a three-line module doc. Declarations unchanged.
- `crates/host/src/platform/x11/link.rs` (210 lines): new `X11Link` with helpers and `From` impls. Not declared in `x11/mod.rs`.
- `crates/host/src/platform/x11/mouse.rs` (77 lines): `X11Mouse` moved. Not declared.
- `crates/host/src/platform/x11/layout_notice.rs` (63 lines): `notify_layout_clients` moved. Test references a missing helper. Not declared.

**Not changed:** `x11/mod.rs`, `windows.rs`, `capture.rs`, `monitor_pool.rs`, `power.rs`, `display.rs`, `arrange.rs`, `monitor_watch.rs`, `cursor.rs`, `typing.rs`, `doctor.rs`, `touchpad.rs`.

**No commits** after `1a8adcd`. **No bug fixes** landed in the working copy.

**Scratch artifacts outside the copy (do not commit):**

- `/tmp/fdplatform/xrun.py` — private Xvfb runner
- `/tmp/fdplatform/base` — clone of the platform repo with temporary repro tests appended; **not** the working copy
- `/tmp/fdplatform/orig` — backup of original `platform/` sources
- `/tmp/fdplatform/target` — cargo target dir used for the repro build
- `/tmp/fdplatform/base-tests` — baseline test binary mentioned in the earlier summary
- `/tmp/platform-tests-before.txt` — baseline test list

---

## 8. Partially implemented or unverified changes

- The three new X11 files and the `mod.rs` comment are partial. They are not compiled, not formatted as part of a successful `cargo fmt` of a wired tree, and not tested.
- `link.rs` drops the original `flush()` calls. Unverified whether that changes pointer tests.
- `layout_notice.rs` test will not compile until `test_windows::private_display` exists or the test is restored to the original form.
- Bug fixes are designed but not applied.
- The `windows/` split was started as a shell write and interrupted; no `windows/` directory exists in the working copy (verified by `find`).

---

## 9. Tests performed and results

### Baseline on the original working copy (verified earlier in the session)

- `cargo test --offline --workspace`: pass
- `cargo clippy --offline --workspace --all-targets -- -D warnings`: pass
- `cargo fmt --all --check`: pass
- Test list saved to `/tmp/platform-tests-before.txt`

### Private Xvfb / KWin on original code (verified earlier)

All of these passed:

- 9 plain ignored tests: `server_downscale_keeps_crop_and_child_pixels`, `window_capture_private_kwin`, `monitor_watch_private_kwin`, `unchanged_framebuffer_still_notifies_layout_consumers`, `buttons_drag_timeout_and_drop_release`, `typing_private_kwin`, `companion_windows_follow_x11_bottom_to_top_order`, `uncatalogued_popup_requires_live_explicit_owner`, `vroid_dropdown_is_discovered_under_its_dialog`
- 1 with `--screen 5120x4800x24`: `server_capture_tracks_third_output_with_nonzero_desktop_origin`
- 6 with `--kwin` and filter `private_kwin`

**Not run:** `catalogue_and_activation_private_x11` (spawns the release host binary and needs a release build). Live-display tests (`capture_cadence_read_only`, `benchmark_full_vs_scaled_readback`, `raw_motion_survives_another_clients_implicit_grab`, `live_move_and_restore`) were not run, correctly, because they need a real or explicitly opted-in display.

### Reproduction on `/tmp/fdplatform/base` (verified)

- `repro_roundtrip_hides_errors`: failed as expected; `roundtrip=Ok(())`, `.check()` returned RandR `SetScreenSize` error.
- `repro_no_damage_ext` and `repro_doctor` with `--no-ext DAMAGE`: both failed with `Unsupported extension`.
- Modified `vroid_dropdown_is_discovered_under_its_dialog`: failed with `vanished catalogue row hid the dropdown`.
- `repro_damage_outside`: failed, but the failing assertion was `"outside is ignored"`, so this run did **not** cleanly prove the freeze. Re-test before fixing.

### Not run after the partial writes

- No `cargo test`, clippy or fmt on the working copy after `link.rs` / `mouse.rs` / `layout_notice.rs` were added. They are not in the module tree, so a compile would still use the original `mod.rs` and should still pass, but that was not re-run.

---

## 10. Outstanding work

### Must do to finish the assignment

1. Re-prove the XDamage sub-rect freeze with a corrected private-Xvfb test. Record `DamageNotify.area`.
2. Wire `link.rs`, `mouse.rs` and `layout_notice.rs` into `x11/mod.rs`, delete the duplicated definitions, restore `flush()` unless a test shows it is unnecessary, restore the layout-notice test guard and original test path, keep `pointer_device_tests` path.
3. Add `From` impls only once. If they live in `link.rs`, `x11/mod.rs` must declare that module.
4. Split `windows.rs` into `windows/` with re-exports. Preserve every test name in `/tmp/platform-tests-before.txt` or update only the module path if no script uses `--exact` on the old path. `catalogue_and_activation_private_x11` is named by README without a module path.
5. Split `capture.rs` and `monitor_pool.rs`.
6. Document, name constants, remove proven dead code.
7. Fix confirmed bugs with regression tests. Re-confirm items 5–9 before changing them.
8. `cargo fmt --all`, `cargo test --offline --workspace`, clippy `-D warnings`, private Xvfb/KWin ignored tests, compare test list, read the full diff, remove stray files.
9. Write the brief's ≤700 word report. List doc corrections. Do not edit docs.

### Keep these test names and paths

From `/tmp/platform-tests-before.txt`, platform tests:

- `platform::touchpad::tests::creates_classified_touchpad_without_emitting_touches`
- `platform::x11::arrange::tests::live_move_and_restore`
- `platform::x11::capture::pacing_checks::capture_cadence_read_only`
- `platform::x11::capture::scaled_checks::{benchmark_full_vs_scaled_readback, server_capture_tracks_third_output_with_nonzero_desktop_origin, server_downscale_keeps_crop_and_child_pixels, window_capture_private_kwin}`
- `platform::x11::cursor::tests::raw_motion_survives_another_clients_implicit_grab`
- all `platform::x11::monitor_pool::tests::*`
- `platform::x11::monitor_watch::tests::monitor_watch_private_kwin`
- `platform::x11::notification_checks::unchanged_framebuffer_still_notifies_layout_consumers`
- `platform::x11::pointer_device_tests::buttons_drag_timeout_and_drop_release`
- `platform::x11::typing::tests::{labels_normal_keys_and_shortcuts, typing_private_kwin}`
- all `platform::x11::windows::tests::*`

If a file becomes a directory module, `windows::tests::...` stays valid only if the test module remains `windows::tests`. Moving tests into child modules changes the path. Scripts that filter by substring (`private_kwin`) still match; `--exact` paths must stay.

---

## 11. Approaches attempted and abandoned

- **Stopped when `BRIEF.md` was missing.** Correct. The brief was written later.
- **Proving bugs in the working copy.** Abandoned in favor of a scratch clone `/tmp/fdplatform/base`, so the working copy stayed original. The clone still contains the temporary tests; do not copy those files back blindly.
- **`git worktree` for the repro.** Considered; a clone was used instead.
- **Finding the test binary under `target/debug/deps/`.** Failed. This package builds the test binary under `target/debug/build/floatdesk/*/out/`.
- **Damage reproduction assertion `"outside is ignored"`.** The test expected outside damage to be ignored. It failed, so that expectation did not match the run. Do not treat the freeze as proven by that command.
- **Editing the VRoid test in the scratch clone** to show the vanished-row bug. It showed the bug, but the working-copy test must stay behaviorally the same unless a separate regression test is added.
- **Writing `windows/` in one shell command.** Interrupted; nothing from that command landed in the working copy.

---

## 12. Prioritized remaining actions

1. Read this report, `BRIEF.md`, and `git status` in `/home/eh930/.cache/fdwork/platform`. Do not touch the live tree.
2. Decide whether to keep or rewrite `link.rs`, `mouse.rs` and `layout_notice.rs`. They are a reasonable start but unwired, and `link.rs` dropped flushes.
3. Re-run the damage experiment on original code with a corrected test before changing capture.
4. Wire shared helpers, then split `windows/`, then `capture/`, then `monitor_pool/`, compiling and testing after each step.
5. Fix only bugs that are confirmed: roundtrip/`.check()`, missing DAMAGE, vanished catalogue row in `window_popups`. Confirm SHM leak, geometry overflow, stale shell snapshot, empty `XDG_STATE_HOME`, and the damage freeze before fixing them.
6. Preserve public paths, grouping tests, `FAR_CHILD_GAP` comment, script test paths, log strings, and saved JSON keys.
7. Run the finish commands and write the 700-word report.

---

## 13. Operational notes for the next agent

- Commands need `required_permissions: ["all"]`.
- Private display tests: `python3 /tmp/fdplatform/xrun.py -- <test-binary> --ignored --exact <name>`. Use `--kwin` for `private_kwin` tests. Use `--no-ext DAMAGE` for the missing-extension case. Use `--screen 5120x4800x24` for the third-output capture test.
- `catalogue_and_activation_private_x11` needs `target/release/floatdesk`. Building release in the working copy is allowed; do not install it over the live service.
- Do not run `adb`, `scripts/verify.py --group integration`, or anything against `DISPLAY=:0`.
- Session copy is being edited concurrently. Re-read its `platform::` uses before renaming anything public.
- `error.rs` belongs to the session agent. Prefer `From` impls inside `platform/x11` over editing `error.rs`.
