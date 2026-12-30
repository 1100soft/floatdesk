#!/usr/bin/env python3
"""Exercise persisted disable/restore transactions with isolated display helpers."""

from pathlib import Path
import json
import os
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
with tempfile.TemporaryDirectory(prefix="floatdesk-power-") as temp:
    folder = Path(temp)
    tools = folder / "bin"
    tools.mkdir()
    outputs = folder / "outputs.json"
    initial = [
        {
            "name": "eDP-1",
            "enabled": True,
            "priority": 1,
            "pos": {"x": 0, "y": 0},
            "size": {"width": 800, "height": 600},
        },
        {
            "name": "Virtual-1-1",
            "enabled": True,
            "priority": 2,
            "pos": {"x": 800, "y": 0},
            "size": {"width": 800, "height": 600},
        },
    ]
    outputs.write_text(json.dumps(initial))
    (tools / "xrandr").write_text("""#!/usr/bin/env python3
import os,json
for row in json.load(open(os.environ['FD_POWER_OUTPUTS'])):
 print(row['name']+' connected'+(' primary' if row['priority']==1 and row['enabled'] else '')+(f" {row['size']['width']}x{row['size']['height']}+{row['pos']['x']}+{row['pos']['y']} {row.get('rotation','')} (normal left inverted right x axis y axis)" if row['enabled'] else ''))
 print('   low 800x600') if False else None
 print('   800x600_low 0.10'+('*' if row['enabled'] else ''))
""")
    (tools / "kscreen-doctor").write_text("""#!/usr/bin/env python3
import os,json,sys
p=os.environ['FD_POWER_OUTPUTS'];rows=json.load(open(p))
assert os.environ.get('QT_IM_MODULE')=='none'
if '-j' in sys.argv:
 for r in rows:r['modes']=[] if os.environ.get('FD_MISSING_MODE') else [{'id':'low','size':{'width':800,'height':600},'refreshRate':.1}]
 print(json.dumps({'outputs':rows}))
else:
 if os.environ.get('FD_REJECT'):sys.exit(1)
 for arg in sys.argv[1:]:
  _,name,action,value,*_=arg.split('.')+['']*2
  row=next(r for r in rows if r['name']==name)
  if action=='disable':
   assert name.startswith('Virtual-')
   if name!=os.environ.get('FD_STUCK'):row['enabled']=False
  elif action=='enable':row['enabled']=True
  elif action=='rotation':row['rotation']=value
  elif action=='mode':row['size']={'width':800,'height':600}
  elif action=='position':row['pos']=dict(zip(('x','y'),map(int,value.split(','))))
  elif action=='priority':row['priority']=int(value)
 for row in rows:
  if row.get('rotation') in ('left','right'):row['size']={'width':600,'height':800}
 json.dump(rows,open(p,'w'))
""")
    for p in tools.iterdir():
        p.chmod(0o755)
    env = dict(
        os.environ,
        PATH=str(tools) + ":" + os.environ["PATH"],
        XDG_STATE_HOME=str(folder / "state"),
        FD_POWER_OUTPUTS=str(outputs),
    )
    binary = root / "target/release/floatdesk"

    def run(action, ok=True, **extra):
        result = subprocess.run(
            [str(binary), "virtual-screens", action],
            env=dict(env, **extra),
            capture_output=True,
            text=True,
            cwd=folder,
        )
        assert (result.returncode == 0) == ok, result.stderr

    run("disable")
    saved = folder / "state/floatdesk/virtual-screens.json"
    snapshot = saved.read_bytes()
    assert json.loads(snapshot)["disabled"]
    assert [r["enabled"] for r in json.loads(outputs.read_text())] == [True, False]
    run("disable")
    assert saved.read_bytes() == snapshot
    run("restore", ok=False, FD_MISSING_MODE="1")
    assert saved.read_bytes() == snapshot
    assert not json.loads(outputs.read_text())[1]["enabled"]
    run("restore")
    assert json.loads(outputs.read_text()) == initial
    assert not json.loads(saved.read_bytes())["disabled"]
    run("restore")
    assert json.loads(outputs.read_text()) == initial
    run("disable", ok=False, FD_REJECT="1")
    assert json.loads(saved.read_bytes())["disabled"]
    run("restore")
    # A rotated screen has the sides of its mode swapped.
    rotated = [
        initial[0],
        dict(initial[1], size={"width": 600, "height": 800}, rotation="left"),
    ]
    outputs.write_text(json.dumps(rotated))
    run("disable")
    # Forget the rotation, as a new configuration would.
    off = json.loads(outputs.read_text())
    del off[1]["rotation"]
    outputs.write_text(json.dumps(off))
    run("restore")
    assert json.loads(outputs.read_text()) == rotated
    outputs.write_text(json.dumps(initial))
    # A second attempt after a partial failure keeps the screens that are already off.
    pair = [
        *initial,
        dict(initial[1], name="Virtual-1-2", priority=3, pos={"x": 1600, "y": 0}),
    ]
    outputs.write_text(json.dumps(pair))
    run("disable", ok=False, FD_STUCK="Virtual-1-2")
    assert [r["enabled"] for r in json.loads(outputs.read_text())] == [
        True,
        False,
        True,
    ]
    snapshot = saved.read_bytes()
    run("disable")
    assert saved.read_bytes() == snapshot
    run("restore")
    assert json.loads(outputs.read_text()) == pair
    # A screen that was switched on again elsewhere since is a new arrangement.
    run("disable")
    moved = json.loads(outputs.read_text())
    moved[2].update(enabled=True, priority=2, pos={"x": 0, "y": 600})
    outputs.write_text(json.dumps(moved))
    run("disable")
    run("restore")
    assert json.loads(outputs.read_text()) == moved
    outputs.write_text(json.dumps(initial))
    # An empty variable means the default directory, not the current one.
    home = folder / "home"
    home.mkdir()
    run("disable", XDG_STATE_HOME="", HOME=str(home))
    assert (home / ".local/state/floatdesk/virtual-screens.json").exists()
    run("restore", XDG_STATE_HOME="", HOME=str(home))
    no_physical = [dict(initial[0], enabled=False), initial[1]]
    outputs.write_text(json.dumps(no_physical))
    run("disable", ok=False)
    assert json.loads(outputs.read_text()) == no_physical
print(
    "PASS snapshot persistence, idempotence, missing-mode preflight, failure recovery, repeated disabling, physical safety, rotation, default directory and exact restoration"
)
