# Handoff: session-area protocol and host refactor

Date of this handoff: Friday 25 December 2026.
Previous agent: Claude Opus subagent, conversation `7d89862e-01f5-478c-835d-2b8a4af16c6b`.
Work tree: `/home/eh930/.cache/fdwork/session` (throwaway git repo, first commit `1a8adcd base`).
This file exists only to transfer context. It is not the integrator report.

Status labels used below:

- **Verified**: observed in source, tests, or tool output.
- **Hypothesis**: plausible, not confirmed.
- **Completed**: already in the working tree.
- **Intended / leftover**: not done, or done only in part.

---

## 1. Original assignment and scope

The parent prompt told the agent to read `/home/eh930/.cache/fdwork/BRIEF.md` first and follow it exactly. The working copy was `session` at `/home/eh930/.cache/fdwork/session`.

Owned area:

- `crates/protocol/**`
- Rust host apart from platform: `crates/host/src/{main,error,session}.rs`, `crates/host/src/session/**`, `crates/host/src/core/**`, `crates/host/src/media/**`
- Another agent owns `crates/host/src/platform/**`

Particular problems named in the prompt:

1. `session.rs` was 1547 lines; `run` spanned about lines 370–1357 and parsed JSON inline, repeating `client.read().unwrap_or_else(...).is_some_and(|c| c.control == from)` for each message. Turn it into a small loop of named steps, one handler per message, one shared authorization helper. Preserve per-message rules exactly: which messages need an authorized client, sequence checks, and `continue` semantics.
2. `Shared` had unrelated atomics and tuple mutexes such as `Mutex<(Vec<Surface>, [f64; 2], Instant)>`. Give tuples named types, document each field, consider one poisoned-lock helper instead of repeated `unwrap_or_else(|e| e.into_inner())`.
3. `window.rs` `start` was about 600 lines (original file was 642 lines).
4. Judge whether `cursor_map.rs` (720) and `control.rs` (1232) split usefully. Tests in their own module file is one option.
5. Protocol: `FrameMeta`, `capture_monotonic_ns`, `workspace.rs`, `allocate_bitrate` may be unused. Check before removing. Wire format and compatibility tests must not change. Kotlin checks `client/android-xr/checks/monitor_management.py`, `pointer_protocol.py`, `rtp.py` also cover the protocol.
6. Check `crates/*/Cargo.toml` for unused dependencies and features.
7. Review for real bugs: stale-state races between connection generations, unbounded growth, integer casts that can truncate, silently ignored errors that should be logged, threads that never stop.

### Brief was missing during the original session

**Verified now:** `/home/eh930/.cache/fdwork/BRIEF.md` exists (mtime 24 Dec 2026 22:48, 7111 bytes). The previous agent searched at start and later and concluded it did not exist. Work proceeded from the prompt text alone.

The brief, now readable, adds constraints the previous session did not apply:

- Edit only the copy. Never touch `~/project/apps/floatdesk`. This handoff file was written into that live tree because the interruption request required `.handoff/subagents/` on the repository. The next agent should still edit only the copy.
- May commit in the copy. Do not push. Integrator takes `git diff` against the first commit. Leave the final state in the working tree or committed, with no stray files.
- Never stop processes by name. Never use `adb`. Never start the host binary against the real display. Never run `scripts/verify.py --group integration`. Never create or remove displays. `cargo test` is safe.
- Run commands outside the sandbox (`required_permissions: ["all"]`).
- Do not edit `docs/`, `AGENTS.md`, or `README.md`. Report what they should say.
- Files under about 600 lines, functions under about 80, cohesion over the number. No one-line wrappers.
- Document every substantive file and function. Comments describe current code, never history.
- Fix confirmed bugs at the root and add a regression test. Suspected bugs go in the report with file and line.
- Behavior stays the same apart from confirmed bug fixes.
- Do not add dependencies.
- Rust checks: `cargo fmt --all`, `cargo test --offline --workspace`, `cargo clippy --offline --workspace --all-targets -- -D warnings`.
- JVM checks: `~/.cache/fdwork/check.sh session [names]`. Related names from the prompt: `monitor_management`, `pointer_protocol`, `rtp`.
- Final report at most 700 words, with a specified outline.

Because the brief was missing, the previous session created private Xvfb displays, ran host binaries, and wrote a comparison harness. That conflicts with the brief's "never create or remove displays" rule. The next agent should not repeat that unless the integrator says otherwise.

---

## 2. Files, functions, and components investigated

### Original layout (commit `1a8adcd`)

**Verified** by `git show HEAD` line counts:

| Path | Lines then |
|---|---|
| `crates/host/src/session.rs` | 1547 |
| `crates/host/src/session/window.rs` | 642, `start` at line 20 |
| `crates/protocol/src/control.rs` | 1232 |
| `crates/host/src/session/cursor_map.rs` | 720 |
| `crates/protocol/src/workspace.rs` | 177, later deleted |
| `crates/host/src/session/transport.rs` | hello/goodbye and some binary handlers |
| `crates/host/src/session/{cursor,streaming,receiver,resources}.rs` | already separate |

Original `Shared` (session.rs lines 122–150) used:

- `rendering: Mutex<(Option<SocketAddr>, bool)>`
- `cursor_claim: Mutex<Option<(String, [f64; 2])>>`
- `cursor_map: Mutex<(Vec<cursor_map::Surface>, [f64; 2], Instant)>`
- `capture_fd: [AtomicI32; 6]`
- per-monitor arrays of atomics
- never-written `view_samples`, `view_capture_ns`, `view_encode_ns`

Original hello lived in `transport.rs`, not in `run`:

```text
generation = client.generation.unwrap_or(0) + 1
then write the new ClientTarget
then clear cursor_map.0
```

After goodbye, `client` is `None`, so the next hello restarted at generation 1.

Original `run` returned `Err` from `socket.recv_from` (around line 1161) and only reached `shared.stop` / worker joins on the success path at the end of `run` (lines 1341–1353). `serve` called `run` and returned its result.

Original window accept incremented a counter, and on limit it decremented then `continue`. A panicking connection thread skipped the decrement because the decrement was at the end of the spawned body, not in a drop guard. **Verified** from `git show HEAD:crates/host/src/session/window.rs` lines 56–61 and the spawned closure.

### Callers and outside references checked

- Host uses `allocate_bitrate` from `streaming.rs`.
- Kotlin `Protocol.kt` still has its own `CursorAssembler` and kind-3 cursor fragments. Host never encoded Rust `cursor_packets`.
- `DeskConnection.kt` around lines 1188–1195 still reads `captureMs` / `encodeMs` and already treats missing values as `"view timing n/a"`.
- Host `Cargo.toml` x11rb features and `ctrlc` `termination` are referenced from platform / SIGTERM handling. Protocol `serde` and dev `serde_json` were only used by deleted workspace code.
- `scripts/` does not parse the session log lines that were grepped (`waiting for a client hello`, `client hello`, `capture made no progress`). A full scripts search for every changed log line was not finished.

---

## 3. Architectural findings and dependencies

**Verified from current code:**

- One control thread is the only writer of `client`, `cursor_map`, `rendering`, and `screens`.
- Cursor worker holds `cursor_map` while reading `client`. Comment in `shared.rs`: never take `cursor_map` while holding `client`.
- JSON messages share one client request-id counter, so one 32-entry reply cache is safe across request types.
- Client also sends its own keyframe requests, which hid the generation bug in normal reconnects. The comparison harness reconnects without sending a keyframe request, which is why the bug showed up there.
- Window streams listen on control port + 2, authenticate by client IP plus `sessionId`, max 8 connections, 1024-byte request cap, 700 ms I/O timeout.
- Cursor map is a 2-second lease (`CursorMap::LEASE`). Goodbye does not clear it. The client renews by resending.
- `window::start` no longer returns a `JoinHandle`. The accept thread is not joined at shutdown. Same as before in effect: original stored the handle in `_window_worker` and dropped it.
- Wire: `VERSION 1`, trailing fields tolerated except `Cursor`, whose pixels run to the end. `decode_payload` documents this.
- `Cursor` encode/decode remains. Rust fragment helpers were removed; Kotlin still fragments.
- Protocol crate now depends only on `thiserror`. Host still uses `serde` / `serde_json`.

Lock order to preserve:

1. Do not hold `client` and then take `cursor_map`.
2. `CaptureSocket` holds its mutex across `libc::shutdown` so the fd number cannot be reused between read and shutdown.
3. Encoder generation is stored with Release after quality and bitrate so a worker that sees the new generation also sees the new settings.

---

## 4. Current structure (completed)

Nothing is committed. `git status` in the copy:

Modified: `Cargo.lock`, `crates/host/src/core/mod.rs`, `main.rs`, `media/{desktop_mask,encoder,gst}.rs`, `session.rs`, `session/{cursor,cursor_map,receiver,resources,streaming,transport,window}.rs`, `protocol/{Cargo.toml,bitrate,control,lib,rtp}.rs`. Deleted: `crates/protocol/src/workspace.rs`.

Untracked:

- `crates/host/src/session/{control,datagrams,display,messages,pointer,shared,topology}.rs`
- `crates/host/src/session/cursor_map/tests.rs`
- `crates/host/src/session/window/stream.rs`
- `crates/protocol/src/control/tests.rs`

Current line counts (**verified**):

| File | Lines | Role |
|---|---|---|
| `session.rs` | 109 | `ServeOpts`, `serve`, `trial`, `stream()` = start / run / shutdown |
| `session/control.rs` | 278 | `Session`, loop steps, `shutdown` |
| `session/shared.rs` | 374 | named shared state, lock helpers |
| `session/messages.rs` | 555 | one JSON handler each, `is_client` gate, reply cache |
| `session/datagrams.rs` | 172 | binary packets |
| `session/display.rs` | 330 | display commands and status |
| `session/pointer.rs` | 177 | input devices, sequence mapping |
| `session/transport.rs` | 133 | send helpers, hello/layout/reload, beacon |
| `session/topology.rs` | 101 | display watcher |
| `session/streaming.rs` | 420 | capture/encode/RTP |
| `session/cursor.rs` | 429 | cursor worker and painting |
| `session/cursor_map.rs` | 388 | routing; tests in `cursor_map/tests.rs` (330) |
| `session/window.rs` | 197 | listener, framing, `ConnectionSlot` |
| `session/window/stream.rs` | 706 | capture, atlas, encode. Over the brief's ~600 guidance |
| `protocol/src/control.rs` | 644 | codec; tests in `control/tests.rs` (445). Slightly over ~600 |
| `protocol/src/rtp.rs` | 299 | H.264 RTP |
| `protocol/src/bitrate.rs` | 101 | `allocate_bitrate` |
| `protocol/src/lib.rs` | 17 | public exports |

Loop in `Session::run` (`control.rs` 131–151): `receive_packets`, `finish_display_job`, `apply_topology_change`, `pointer.expire`, `publish_shell_change`, `send_heartbeat`, `check_streams`, 8 ms sleep.

Authorization as implemented:

- All JSON `Workspace` messages: `handle_message` returns immediately unless `shared.is_client(from)`. Then unknown types, including `aimHover`, are ignored.
- Display commands, including binary `MonitorCommand`: `handle_display_command` also requires `is_client`. A command during a display job is dropped; the client retries.
- Pointer move/click/touch: `pointer_position` / `click_position` / touch filter `client.control == from`.
- Goodbye and NACK: `is_client`.
- Hello: any peer may take over. Same control address and video port is a no-op repeat.
- Keyframe request: any peer. Documented in `datagrams.rs` lines 12–13. Left unchanged on purpose.
- Window TCP: `is_client_ip`, then `sessionId`.

Sequence rules kept:

- Cursor claim / cursor map: `Newest`, older sequence from the same peer is stale; equal is a renewal.
- Gaze focus and window action: older request id from the same peer is superseded. Window actions are per window id; `window_actions` retains only the current peer.
- Pointer/click sequences wrap (`is_newer`).
- Reply cache survives goodbye, so a reconnecting client that retries `focus` request 1 still gets the old reply. Comparison step `replay survives reconnect` matched on both binaries.

---

## 5. Bugs, regressions, and inconsistencies

### Confirmed and fixed (completed)

These were treated as confirmed from code. Several have unit tests. The generation bug also has runtime evidence.

1. **Client generation restarted at 1 after goodbye.**  
   Cause: original `transport.rs` used previous client's generation or 0, plus 1. After goodbye the client was `None`, so the next hello was generation 1 again. Capture worker forces a keyframe only when `target.generation != seen_client` (`streaming.rs` 234–238).  
   Effect: reconnecting from the same port could look like the same client and get no forced IDR. Production clients also send keyframe requests, which masked this.  
   Fix: `Session.client_generation` starts at 0 and only increments (`control.rs` 39–40, 115; `datagrams.rs` 86–88).  
   Evidence: comparison reconnect without a keyframe request. Baseline: `IDR None` within 3 s on every baseline run. New binary: IDR in 41 ms, then 32/30 ms, then 13 ms.  
   **Missing:** no unit test. Brief asks for a regression test on confirmed bugs.

2. **New hello became visible before old cursor map and claim were cleared.**  
   Original order: write new `ClientTarget`, drop the write lock, then clear map surfaces. Cursor worker could route the new generation through the old topology.  
   Fix: `datagrams.rs` 82–88 clears surfaces and claim, then increments generation, then publishes the client.  
   **Missing:** no dedicated test.

3. **`run` error skipped worker shutdown.**  
   Original `recv_from` error returned from `run` before stop/join.  
   Fix: `session.rs` `stream()` always calls `shutdown()` after `run()`.  
   **Missing:** no test that injects a socket error.

4. **Capture socket number could be reused between load and shutdown.**  
   Original watchdog loaded `capture_fd` then called `shutdown`.  
   Fix: `CaptureSocket` (`shared.rs` 144–169) holds the mutex across shutdown. Test: `a_capture_socket_is_withdrawn_when_its_guard_drops`.

5. **Panicking window connection leaked one of 8 slots.**  
   Fix: `ConnectionSlot` frees on drop (`window.rs` 82–93). Test: `connection_slots_are_bounded_and_freed_on_drop`.

6. **GStreamer pipeline that failed mid-stream returned no samples and no error.**  
   Fix: `gst.rs` `pull` checks `bus_error(0)` when `app_pull` returns null (247–254). Test `a_failed_pipeline_reports_its_error_instead_of_stalling` in `encoder.rs` 448–457. Previous agent stated this test fails without the fix. That mutation check was not re-run in this handoff.

7. **Bitrate share could overflow `u32` at huge budgets.**  
   Fix: weighted share in `u64` (`bitrate.rs` 50). Test `large_budgets_do_not_overflow_the_weighted_share`.

8. **`video_port + index` could overflow `u16` and panic in debug.**  
   Fix: `ClientTarget::monitor_port` uses `wrapping_add` (`shared.rs` 53–54).

Also logged now, where the original ignored or dropped the error: shutdown-handler failure, virtual-display script failure, topology read failure, oversized workspace status once (`display.rs` 267–274), input release failures (`pointer.rs` 42–48), window accept errors (`window.rs` 52–59), companion capture/listing failures, control send errors at debug.

Hand-pointer move failure now logs `hand pointer move failed`. Previous agent judged that consistent with existing pointer-move warnings. Log text change was not re-checked against every script.

### Left unchanged on purpose (report, do not "fix" without confirmation)

- Keyframe requests accepted from any peer (`datagrams.rs` 61–67).
- Reply and sequence history survive reconnect so retried display commands do not run twice (`messages.rs` 24–26). Comparison confirmed `replay survives reconnect`.
- Cursor map lease can last up to 2 s after goodbye.
- `window_actions` keeps one entry per window id for the current peer. Unbounded if a client names a new window id forever. Same shape as before.
- Window accept thread is not joined. Process exit ends it. `shared.stopping()` stops the loop, but `shutdown` does not wait for it.
- Capture that reconnects mid-stop could hang; previous agent judged this pre-existing.

### Suspected, not changed

- `ConnectionSlot::take` uses `fetch_add` then `then_some`. On overflow the slot drops and decrements. That matches the original increment-then-decrement. Not a new bug.
- `window/stream.rs` `header` refreshes occluders every 100 ms (`REFRESH`). After pause, priming forces a new frame, but the occluder list may still be the cached one or a freshly queried one depending on timing. See section 8.
- `Shared::stream` indexes `streams[index]` with no clamp. Protocol and monitor index are expected to stay below `MAX_MONITORS` (6). If a caller passes a larger index, this panics. Original arrays were also length 6.
- `cursorMap` scale rounding `(v * 1000.0).round() as i32` can truncate non-finite values; invalid maps are rejected before that if the validity check runs first. Worth a line-level look, not a confirmed bug.
- `resources.rs` still uses one-letter names in several places. Brief naming rules were not applied.

### Split hazard that was caught and put back

While splitting `window.rs`, background-capture and panel-offset failures were about to sit inside the companion-capture retry `match`. That would have turned those failures into retries (`Reply::Unchanged`) instead of closing the stream. Previous agent moved them back outside the retry. **Verify this again in the final diff.** Current `next_frame` retries only the `compose` error when `attached` is non-empty (`window/stream.rs` 222–233). `open_popup_captures` and `owner_part` use `?` and still close the connection.

---

## 6. Proposed solutions and rationale

Already applied, and the next agent should keep them unless the brief or a failed check says otherwise:

- Split by responsibility, not by line count alone. `cursor_map.rs` stayed one routing module; only tests moved. `control.rs` kept encode/decode together; only tests moved. That judgment still looks right: routing and codec are each one job.
- One `is_client` helper for JSON and display commands. Binary input still filters on `client.control == from` inside the position helpers, which is the original rule.
- Named types for the old tuples: `Rendering`, `CursorClaim`, `CursorMap`, `CaptureSocket`, `StreamState`, `EncoderSettings`, `VideoCounters`, `RepairBudget`, `CachedRtp`, `CursorSprite`, `ClientTarget`.
- Poison recovery: `lock` / `read` / `write` in `shared.rs`. Session modules use them. Platform still has its own `into_inner` calls; those are outside this area.
- Remove only protocol items with no remaining reference: `workspace.rs`, `FrameMeta`, `cursor_packets`, `CursorAssembler`, `ProtocolError::CursorFragment`, `MAX_DATAGRAM`, unused re-exports. Keep `Cursor` packets and `allocate_bitrate`.
- Keep wire tests. Replace the removed cursor-fragment test with `cursor_roundtrip_keeps_every_trailing_pixel_byte`.

Still intended by the brief, not done:

- Documentation pass to the brief's rustdoc standard. A crude scan found most public items undocumented. Examples: `ServeOpts`, `serve`, `Session` fields beyond a few comments, `cursor_loop`, most of `cursor_map.rs`, protocol kind constants, `window.rs` constants.
- Function-size pass. Measured over 80 lines: `GstEncoder::start` 88 lines (`encoder.rs` 193–280), `capture_loop` 85 (`streaming.rs` 194–278), `encode_payload` 151 (`control.rs` 201–351). `window/stream.rs` is 706 lines. Several other functions may be over 80 if counted differently; the scanner was crude.
- Name magic numbers and one-letter locals where the brief requires it, without inventing reasons.
- Regression tests for the generation, hello-order, and shutdown fixes.
- Final `cargo fmt`, clippy `-D warnings`, `cargo test --offline --workspace`.
- JVM checks named in the prompt.
- 700-word integrator report. Do not edit docs; list corrections.

Doc corrections to report, not edit:

- `AGENTS.md` system map still says the protocol crate has "RTP H.264/HEVC, workspace math" and describes `session.rs + session/` as the old layout (`window.rs`, `cursor.rs`, `cursor_map.rs`).
- `README.md` line 97 still says "Control datagrams, RTP and workspace math".
- Copy docs are the older set (`architect-handoff.md`, `xr-regression-requirements.md`, …). There is no `docs/architecture.md` or `docs/open-issues.md` in this copy. The live repo's `AGENTS.md` that the Cursor workspace injects is newer than the copy.
- `DeskConnection.kt` still mentions `captureMs` / `encodeMs`. Host no longer sends them. Client already handles absence. That file is outside this area.

---

## 7. Changes already implemented

Completed in the copy, uncommitted:

**Protocol**

- Deleted `workspace.rs` after a whole-tree search found no references.
- Removed unused re-exports and helpers listed above. `lib.rs` now exports `allocate_bitrate`, `MonitorLoad`, control types, RTP types.
- `decode_packet` calls `decode_payload` and bounded readers.
- `Depacketized::AccessUnit` lost its always-zero payload field. Internal RTP constants and `split_annex_b` are private.
- Protocol `Cargo.toml`: `serde` and dev `serde_json` removed. `Cargo.lock` updated.
- Compatibility tests kept in `control/tests.rs`. Header comment says the bytes are shared with `net/Protocol.kt`.

**Host session**

- `session.rs` is the entry. `serve` still creates or opens the display; `stream` always shuts the session down.
- `core::data_dir()` is shared by `serve` and `main.rs` tray launch.
- Modules listed in section 4.
- Bug fixes in section 5.
- `resources.rs` no longer emits never-written `captureMs` / `encodeMs`.
- `receiver.rs` uses explicit imports.
- `media/encoder.rs`: unreachable H.265 branches and duplicate constructors removed. `open` delegates to `open_scaled_quality`.
- `media/desktop_mask.rs`: `apply_at` folded into `apply`; atlas-offset test removed because it only tested the removed helper.

**Host Cargo.toml:** unchanged. Previous agent judged every dependency used.

**Outside the copy, not source:** `/home/eh930/.cache/fdwork/session-checks/` contains `compare.py`, `floatdesk-baseline`, `floatdesk-new`, their logs, and `fuzz/` (old vs new decoder). `session/target` is about 940 MB. Brief says no stray files in the copy; `target/` is a build directory. `session-checks` is beside the copy, not inside it.

**Edits outside the owned area:** none intended. Platform files were not modified. Kotlin was not modified.

---

## 8. Partially implemented or unverified changes

- Refactor is in the tree and compiled into `session-checks/floatdesk-new` at 24 Dec 23:00. Source files are older than that binary (`window/stream.rs` 22:57, `session.rs` 22:52), so the compared binary matches the current tree **as of this handoff**, unless someone edits later.
- Brief rules were not applied: documentation, size limits, no-display rule, JVM checks, full fmt/clippy/test at the end, 700-word report.
- Full self-diff for accidental behavior change was not finished. The comparison covers a large slice of control behavior, not the whole diff.
- Generation fix is confirmed on the private display harness, but that harness itself violates the brief if the brief is binding.
- Occluder mismatch was **not** a code regression. See tests below.
- `floatdesk-live.service` was not touched. Good.
- No commit was made. Brief allows commits in the copy; the previous session chose not to because the brief was missing.

---

## 9. Tests performed and results

Recorded by the previous session; **not re-run** during this handoff except for reading logs and source.

| Check | Result |
|---|---|
| `cargo fmt` | reported clean at the time |
| `cargo clippy --offline --workspace --all-targets -- -D warnings` | reported clean at the time |
| `cargo test --offline` | 69 host passed, 19 ignored (private/live X); 20 protocol passed. Current tree has 88 `#[test]` in host and 20 in protocol, including ignored ones. Recount before reporting. |
| Decoder fuzz, old vs new | 30 million packets, identical results, about 10.4 million accepted |
| New release binary: `check-render-pause`, `check-static-stream`, `check-display-worker` | passed |
| Baseline binary, earlier: those three plus `check-gaze-focus` | previous session started them; the later "not run after the change" list includes `check-gaze-focus` |
| Not run after the change | `check-gaze-focus`, `check-tray-polling`, `check-serve-existing`, `check-virtual-screen-power`, JVM checks, headset |
| `scripts/verify.py --group integration` | not run; brief forbids it |
| `adb` | not used |

### Comparison harness

Path: `/home/eh930/.cache/fdwork/session-checks/compare.py`.

It starts private Xvfb + KWin, two `xclock` windows, a fake `kscreen-doctor`, and `floatdesk serve --existing` on loopback. It never sends touchpad packets, because uinput is not private to the test display.

First full attempt: baseline finished the scenario and printed `IDR None`, then `TemporaryDirectory` cleanup failed with `OSError: [Errno 107] Transport endpoint is not connected` on `/tmp/fd-compare-*/runtime/doc` (FUSE mount from a portal under the private D-Bus session). New binary had not run.

Cleanup was added: unmount `runtime/doc` after processes exit. The rerun completed.

Baseline vs new, verbose, 71 steps: **1 differ**, `stream resumed` occluders. Baseline had `[[600, 300, 400, 328]]`, new had `[]`. Reconnect IDR: baseline none, new 41 ms.

Follow-up pairs, after the interrupted session had already received the tool output but before it wrote a conclusion:

| Pair | IDR | Diffs |
|---|---|---|
| baseline vs baseline | none / none | 1: `stream resumed` occluders, opposite direction |
| new vs new | 32 ms / 30 ms | 1: `stream other size` occluders |
| new vs baseline | new 13 ms, baseline none | **0 of 71** |

**Verified conclusion:** the occluder list is timing-dependent. `windows::occluders` is refreshed at most every 100 ms (`window/stream.rs` 575–579). The same binary disagrees with itself. Cross-binary replies otherwise matched, including authorization, encoder clamps, focus replay, gaze stale/replay, window actions, hand pointer, cursor map lease, clicks, display command replay, window stream pause/resume, slot limit 8, goodbye, reconnect layout, and replay across reconnect.

Leftovers at handoff time:

- No `/tmp/fd-compare-*` directories.
- No Xvfb or xclock from the harness.
- `/usr/bin/kwin_x11 --replace` pid **5879**, started Thu 10 Dec 2026 09:22, is the user's session. Do not stop it.
- `session-checks` binaries and logs remain.
- `session/target` remains.

---

## 10. Outstanding investigations and implementation tasks

Priority order for the next agent:

1. Read `/home/eh930/.cache/fdwork/BRIEF.md` and `AGENTS.md` in the copy. Decide which brief rules override the prompt. Do not edit the live Floatdesk tree.
2. If the brief's "never create or remove displays" stands, do not rerun `compare.py` or the Xvfb scripts. Rely on `cargo test` and the JVM checks. The comparison results above are already recorded.
3. Re-read the full diff against `1a8adcd` for behavior changes, especially `window/stream.rs` error paths, hello order, shutdown, log text, and removed protocol exports.
4. Add regression tests for confirmed bugs that still lack them: generation never restarts across goodbye; cursor state cleared before the new client is published; shutdown runs after `run` fails. Keep tests free of a real display if the brief requires that.
5. Apply the brief's documentation, naming, and size rules without changing behavior. `window/stream.rs` and `encode_payload` are the obvious size leftovers. Do not add wrappers.
6. Run, outside the sandbox, in the copy: `cargo fmt --all`, `cargo test --offline --workspace`, `cargo clippy --offline --workspace --all-targets -- -D warnings`.
7. Run `~/.cache/fdwork/check.sh session monitor_management pointer_protocol rtp`. If a check fails because a Rust file moved, fix the check only if the brief allows a file-name update; otherwise the change is wrong. These JVM checks are Kotlin-side and should not need Rust file names.
8. If displays are allowed by the integrator, remaining host scripts are `check-gaze-focus`, `check-tray-polling`, `check-serve-existing`, `check-virtual-screen-power`. Brief currently forbids creating displays and forbids `verify.py --group integration`.
9. Search `scripts/` for every log string that changed.
10. Write the integrator report in at most 700 words, in the brief's outline. Include: brief was missing during the first pass; docs corrections; suspected bugs with file and line; what was run.
11. Leave no stray files in the copy. `session-checks` is outside the copy; ask before deleting it, because it holds the only baseline binary and comparison evidence.
12. Do not commit unless the brief's "you may commit" is accepted and the user or integrator wants it. Do not push. Do not use `git stash`.

Suspected items to list, not fix, unless newly confirmed:

- Keyframe request from any peer: `datagrams.rs` 61–67.
- Reply history across reconnect: `messages.rs` 24–26.
- Cursor lease after goodbye: `shared.rs` 137–141.
- `window_actions` growth: `messages.rs` 33, 346–351.
- Window listener thread not joined: `window.rs` 41–42, `control.rs` 155–167.
- `DeskConnection.kt` 1188–1195 still reads fields the host no longer sends.

---

## 11. Approaches attempted and abandoned

- Stopping to wait for the brief. Abandoned because the prompt was detailed and the copy was isolated. The brief later appeared; the next agent must apply it.
- Putting poison-recovery helpers in `core` for platform code. Abandoned: platform is another agent's area. Helpers stayed in `session/shared.rs`.
- Removing Rust cursor packet support because the host never sent fragments. Abandoned: kind 3 is still the wire format, and Kotlin still decodes it.
- Resetting reply/sequence history on hello. Abandoned: a retried display command across goodbye could run twice. Comparison expects replay to survive reconnect.
- Fake window manager in Python. Not needed once KWin was available.
- Sending touchpad packets in the comparison. Abandoned: uinput reaches the real desktop.
- `TemporaryDirectory` cleanup without unmounting the portal FUSE path. Failed once; `compare.py` now runs `fusermount -uz` on `runtime/doc`.
- Treating the first occluder diff as a regression. Abandoned after same-binary reruns disagreed with themselves and new-vs-baseline matched.
- Running the host against the real display. Not done.
- Committing. Not done.

Sandbox note: writes to the copy from the shell failed with permission denied. The Write tool worked. Commands that build or run the host need `required_permissions: ["all"]`. `CARGO_TARGET_DIR` in the environment pointed at a sandbox cache; builds used `CARGO_TARGET_DIR=$PWD/target`.

---

## 12. Exact interruption point

The previous turn had just finished two shell calls:

1. Comparison reruns: baseline/baseline, new/new, new/baseline. The new-vs-baseline run printed `71 vs 71 steps, 0 differ`. Same-binary runs each differed once on occluders.
2. Source grep showing window-stream occluder refresh and the original pause path.

The model had already written, before those calls returned: the reconnect fix looked confirmed, one of 71 steps differed on occluders, and it would rerun each binary to see whether that was timing. The tool results came back. The turn then ended with `Other Models usage limit reached` before any conclusion, remaining checks, diff review, or integrator report.

This handoff agent did not continue the implementation. It only re-read the tree, the now-present brief, and the comparison outputs, and wrote this file.

---

## 13. Prioritized remaining actions

1. Read the brief and the copy's `AGENTS.md`. Follow the brief. Edit only `/home/eh930/.cache/fdwork/session`.
2. Review the uncommitted diff against `1a8adcd`. Confirm the window-stream retry boundary and the hello/generation/shutdown fixes.
3. Add the missing regression tests for those confirmed bugs, without a real display if the brief requires that.
4. Finish brief work: rustdoc, names, oversized files/functions, no history comments.
5. Run fmt, clippy `-D warnings`, and workspace tests in the copy, outside the sandbox.
6. Run the three JVM checks named in the prompt.
7. Do not create displays or rerun `compare.py` unless the integrator overrides the brief. The comparison already shows matching control transcripts and the generation fix.
8. Report doc corrections, suspected bugs with file and line, and anything left undone. Keep the integrator report within 700 words.
9. Do not touch pid 5879, the live service, `adb`, or `~/project/apps/floatdesk` except this handoff directory.
