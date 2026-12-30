# Instructions for agents

Floatdesk streams an X11/Plasma desktop to an Android XR headset. The documentation is written for people. This file adds
only what an agent needs on top of it.

## Read first

1. [Architecture](docs/architecture.md): how the code is organized, the design decisions and where to change things.
2. [Behavior requirements](docs/xr-regression-requirements.md): the contract with the wearer.
3. [Open issues](docs/open-issues.md): what is broken, unverified or postponed.
4. [Crash routes](docs/xr-crash-routes.md): before touching native surfaces, materials, meshes, colliders or wake.

[docs/history](docs/history/README.md) is an archive. It describes features that were changed or removed. Never restore
behavior from it.

## December refactor

The refactor is integrated. The [final report](.handoff/FINAL_REPORT.md) and [progress ledger](.handoff/PROGRESS.md)
record the modules, checks and remaining headset verification. Use the latest integrated source tree, including
uncommitted changes. Old area reports and copies are evidence only.

## Keep the architecture

The package layout, file ownership and design decisions in the [architecture guide](docs/architecture.md) are binding.
A feature or fix fits into them. Changing the structure itself, or reversing a design decision, needs the user's
agreement first.

- **One owner per job.** Extend the file that the guide names as the owner. Do not add a second path, a copy of a rule or
  a "temporary" bypass next to it. If nothing owns the job, create a file in the package that fits and add it to the guide.
- **Coordinators stay thin.** `WorkspaceRuntime.kt`, `WorkspaceFrameLoop.kt`, `WindowMagnifierPanel.kt`,
  `DesktopScene.kt`, `DeskConnection.kt`, and on the host `session.rs`, `platform/x11/windows.rs` and `monitor_pool.rs`
  connect and order the work. New logic goes into the file for that task, and they call it.
- **Split by task, not by size.** Aim for at most about 600 lines per file and 80 per function. Do not grow a file that is
  already larger: put new work beside it. Do not merge split files again, and do not add general "utils" or "helpers" files.
- **Dependencies point down.** Client packages never use the runtime in the root package. It passes them state and
  callbacks. `geometry` and `workspace` get no new Android or SceneCore imports. On the host, `core`, `media` and
  `platform` never use `session`.
- **Decisions stay testable.** Math and policy live in files without Android types and have a JVM check. Effects, native
  calls and Compose code only apply the result.
- **State has one home.** Remembered runtime state belongs in `WorkspaceRuntimeState.kt`, and effects and the frame loop
  read it at each use. Settings and layout change only through `WorkspaceFile` and `WorkspaceStore`.
- **Shared rules have one function.** For example, only `PaneKeys.kt` builds or reads pane keys, only `ViewLayers.kt`
  defines depth, and native surfaces go through the lifecycle, ticket and mesh gate described in the crash routes.
- **The guide stays true.** When a file is added, moved, renamed or gets another job, update the guide in the same change,
  and the [checks README](client/android-xr/checks/README.md) if a check changes. New files start with a comment that says
  what they are for. New types and nontrivial functions say why they exist, with units, spaces and threads where they matter.

Keep structural moves separate from behavior changes, so that each can be checked alone. If the guide and the code disagree,
find out which one is right and fix it. Do not treat the difference as permission to add another pattern.

## Rules

- Other agents work in this tree. Check `git status` and recent history first, and keep their changes.
- Never use `git stash`. Do not commit unless you are asked to. Never commit `.agent-artifacts/`.
- Never run `adb logcat -c`. It erases crash evidence.
- Follow `.cursor/rules/adb-headset.mdc` before saying that the headset is not connected.
- `floatdesk-live.service` runs `target/release/floatdesk` from this checkout. Do not replace that binary or restart the
  service without asking. Build releases and run the integration group in a separate copy.
- Stop only processes you started, by PID. Never stop processes by name.
- Do not change gesture thresholds or timing as a side effect of other work.
- Do not ask the wearer for forced wakes, outages or repeated stress runs. Intermittent problems are left to the logs.
- Run Android builds with `GRADLE_USER_HOME=$HOME/.gradle` outside the sandbox. Run the integration group outside the
  sandbox too, because it signals child processes.

## Working on a change

- Find the package that owns the behavior in the architecture guide and change it there. If two paths need the same rule,
  move the rule into one function first.
- For a regression, name the behavior that was lost, fix the cause, and add a check for the rule.
- When behavior changes on purpose, edit the statement in the requirements. Do not append dated notes. Decisions go into
  the architecture guide, unresolved problems into open issues, and crash incidents into the crash history.
- Run `python3 scripts/verify.py`, and `--group android` for client changes.
- Report what the checks showed separately from what was seen on the headset, and list what still needs the headset.

## Review checklist

- Is each new piece of logic in the file that owns that job, with no second path for the same rule? Did a coordinator or an
  already large file grow? Does the architecture guide still describe the result?
- Is presented geometry used wherever a surface is already presented?
- Can a native surface, material or collider be replaced or released while something still uses it? Does each new mesh go
  through the gate, and does each new native call have a journal line before it?
- Can the change create, replace or retire more than one native surface in the same frame?
- Could a computed pose be saved, or a saved object be placed relative to the head?
- Does anything use gravity, a world axis or a yaw-only rotation?
- Do drawing, input and readiness use the same pane and frame? Are slots, window IDs, regions and surfaces kept apart?
- Are saved keys and protocol fields compatible with older versions?
- Do flat and curved, startup and mode switch, and normal and enlarged desktops take the same path?
- Does it bring back something that was removed on purpose?
