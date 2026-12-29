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

## Continuing the refactor

For the unfinished December refactor, follow the [sequential implementation plan](.handoff/IMPLEMENTATION_PLAN.md).
Take one module at a time and update [progress](.handoff/PROGRESS.md) with verification and the restart point.
Read the [handoff](REFACTORING_HANDOFF.md) and relevant area report for evidence before importing old copy changes.
Use the latest integrated source tree, including uncommitted changes.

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
