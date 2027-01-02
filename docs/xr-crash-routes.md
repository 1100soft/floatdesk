# Crash routes

Read this before touching native surfaces, materials, meshes, colliders or wake. It lists the known crash signatures, the
rules they led to, and how to handle a new one. The dated incidents with their reports are in
[crash incidents](history/crash-incidents-2026.md).

A native abort kills the process from a renderer thread, often after the operation that caused it has returned. A build
that passes, or a pane that reports ready, is no evidence that a crash is fixed.

## Signatures

| Signature | Where it has happened | State |
| --- | --- | --- |
| SplitEngine `unknown material instance id`, SIGABRT on `imp_bg_wk` | Cold start, wake, Reset support, Reconnect, restoring a slot, companion windows, two-hand guides. Usually 50 to 800 ms after a curved surface was created, attached or first presented. | Open. The abort [reports an older failure](#aborts-that-report-an-older-failure). Rejections were observed [during startup and use](#when-the-renderer-rejects), with evidence implicating [repeated instances of loaded models](#copies-of-a-loaded-model). |
| Filament `Backend CommandStream overflow` in `flush` | Surface and collider creation during replacements, entering Layout, long curved desktop resizes. | Cause known: the renderer's command queue was never emptied, and something flushed it with more than 3 MB waiting. `RendererQueue` empties it every 2 seconds. Fixed: no such crash in 4.6 hours and 41,500 shapes. |
| SplitEngine `Renderable doesn't exist for entity` | 40 to 600 ms after a wake from full standby, before the app creates anything. | Open. The stale entity is unknown. It aborts in the same call as the one above, for the same reason. |
| SIGSEGV in `nSetStereoSurfaceEntityCanvasShapeCustomMesh` | Curved desktop, after 8,000 to 14,000 shapes, usually 30 to 40 minutes. | Same cause: the queue ran past its 6 MB. Fixed the same way. |
| Gray scene, process alive | The app was started while the headset slept, usually by installing a build. Android XR then withholds `SPATIAL_UI` and `SPATIAL_3D_CONTENT` also after waking. | Cause known: true for every gray scene in the wake histories, and for no other start. `MainActivity` now ends its task when it is created asleep. This is not a surface problem. |
| Duplicate material, texture still borrowed | Older mode switches and cancelled model loads. | Fixed by never closing the model of a collider. `TouchLayerPool` keeps them all. |
| SIGSEGV in `nDisposeAllResources` | Final teardown of the activity. | Avoided: Back moves the task to the background. |
| ANR in `setExternalTextureSurfaceSize` | Startup with the screen off. | Fixed by sizing the surface in the resumed frame loop. |
| `Cannot get scale in ActivitySpace with a null parent` | Wake, before the scene is parented again. | Fixed by skipping the frame. |
| Plasma session crash on the host | Removing an extra XInput master pair. | Never create or remove one. |

## Aborts that report an older failure

Both SplitEngine signatures abort at the same place, in `registerBuffer`. All twelve saved reports have the same stack.
That call only hands over new shared memory and is not what failed:

- SceneCore packs its changes into shared memory and announces them to the renderer in the system's process with a one-way
  call. The app gets no answer.
- When the service rejects a change, for example in `UpdateRenderables`, it processes nothing more of this kind from this
  app. The picture stands still from then on, and the connection does not recover.
- Every new curved shape registers a buffer of its own for its mesh. The service then first returns the stored error, and
  the library aborts the process. Measured: 117 registrations for 115 journaled shapes in 41 seconds, and none while no
  shape changed.

So the abort comes with the first shape after the rejection, and the rejection lies between the last two shapes. The last
shape is not the cause. In all nine unknown-material reports with a usable journal, the last logged shape before it is the
one that created a new surface, 0.4 to 1.4 seconds earlier. The journal only counts repeated shapes with the same number
of vertices, so an unlogged one can lie between them. Catching the exception would not help, because the connection is dead.

The service has a message for the rejection, `Bridge error for ID …` under the tag `ImpView`, but writes it only when the
system property `ix.sysui.imp_log_enabled` is on as the system UI starts. It is unset on the headset, and the built-in
default is off. `adb shell dumpsys spf_renderbridge` shows how many buffers and failed registrations there were.

The material ID does not tell which surface is concerned. The app's side counts all its objects with it. In eight
processes it was twice the number of shapes plus 86 to 146, which only shows that the object was new. A material is created
by a request of its own, not in the stream of the other changes. SceneCore waits for the reply when it loads a model, but
not when it [copies one](#copies-of-a-loaded-model).

The app asks for the stored error itself before each new shape (`RendererCheck`). It offers a registration whose stated
size does not match its memory. The service refuses that and only its statistics change: in `dumpsys spf_renderbridge`
every question adds one to the failed registrations and takes one from the current buffers, which therefore goes below
zero. On the headset a question takes 0.5 ms on average and 3.7 ms at most, about five times a second. While the
connection is alive the reason is the size, and after a rejection it is the stored error, both as an ordinary Java
exception. `sendRequest` is no such test: it does not look at the error. After a rejection the app submits no more
shapes and the picture stays frozen instead of the process aborting. The journal then has an `op=rejected` line with the
reason, the time since the last healthy answer and the last eight shapes. An abort is still possible if the rejection
comes between the question and the shape, or if a surface is created outside the submission gate, like the flat desktop
that Compose creates.

Reusing a surface aborts as well. In PID 16965 no new shape followed the `op=rejected` line. A menu took over an existing
surface 0.3 seconds later (parent, collider transforms, producer), and the process aborted 11 ms after the last of the
collider's lines. Which of these calls registered the buffer is not known. They do not pass the submission gate.

That line also narrows the cause. The renderer was still healthy 74 ms after a new video surface was created and failed
within the next 0.47 seconds, while the surface got its collider and producer, was shown, and was hidden again. For 1.5
seconds after a new object the app now asks in every frame, so `healthy_ms_ago` is about one frame for the next one.

## When the renderer rejects

The journals of 54 processes, 40 hours in all, were compared on 1 January 2027:

| Created | Number | Followed by the abort |
| --- | --- | --- |
| Surface with a touch layer, in the first 30 seconds of a process | 253 | 0 |
| Surface with a touch layer, later | 229 | 10 |
| Surface without a touch layer, later | 116 | 0 |

The difference between the last two rows has a probability below 1 in 1000 if the touch layer did not matter. The touch
layer is a glTF model with a collider, so its materials are the main suspect. That is a correlation, not a proof. Popups
of the panels (221) and menus (24) were by far the most frequent surfaces created in use. So they now
[share surfaces that are created in advance](architecture.md#menus-share-one-surface).

The desktop's video is also resized now and then. Before 1 January 2027 a pane could begin to create its surface in the
middle of that. Of 12 such cases in the journals 5 were followed by a rejection, 2 of them in the build below. At any
other time it was 8 of about 3,700. Others passed without trouble, so this is a risk and not the cause. The resize now
holds the ticket itself.

Creating many surfaces at the start is a risk of its own. On 1 January 2027 a build also prepared the surfaces of the
empty places for magnifiers, four more with a touch layer. Started again and again on the same headset:

| Version | Starts rejected within 15 seconds |
| --- | --- |
| With the spare surfaces, before and after a restart of the headset | 2 of 3, then 8 of 8 |
| The same with one or the other half of four speed-ups in the frame loops | 2 of 6 and 3 of 6 |
| The commit before (`603d8db`) | 1 of 8 |
| The first version without the spare surfaces | 1 of 8 |
| The same with a model for each touch layer | 0 of 24 |

Each rejection came within a quarter of a second of a new touch layer. Restarting the headset did not help. The speed-ups
were blamed first and wrongly, because nobody had started the old version in the same way. About one start in eight is
rejected without the spare surfaces too. With one model for each instance, the
speed-ups passed nine of nine starts.

### Copies of a loaded model

Until 1 January 2027 all touch layers with the same grid were instances of one loaded model. In the journals of 60 starts
of that day:

| Touch layer | Number | Followed by a rejection |
| --- | --- | --- |
| First instance of a model | 116 | 0 |
| Later instance of the same model | 427 | 29 |

If both were equally likely to be rejected, the first row would have a probability of about 0.0003. The library fits this.
`SplitEngineGenericMaterial::Create`, used for loading, returns a future that is fulfilled after the renderer's reply.
`Duplicate`, used for another instance, returns at once. In the renderer, the message comes from looking up the material of
a renderable. So the renderer probably meets the triangles of a copy before its material. How they get out of order has not
been observed. First instances are also made earlier in a start than most others, which the numbers alone cannot separate.

The grab guides show the same without any touch layer. The up to 28 parts of an outline were instances of four loaded
models. On 23 December 2026, 12 processes built an outline, and 8 of them aborted on an unknown material 0.01 to 0.46
seconds after such a part. The last touch layer was 5 to 163 seconds old by then.

Each touch layer now has [a model of its own](architecture.md#every-native-instance-has-a-model-of-its-own). With
that, 24 starts in a row with 216 touch layers passed. At the earlier rate of one in eight this has a probability of 0.04.
That build also held the surface ticket during resizes of the desktop's video. An outline of
the grab guides is now a single instance too. Three starts on the headset each built one without a rejection.

## Rules

1. Replacing a surface, material, mesh or collider is a transaction. Detach the producer, then the input, then unparent
   the geometry.
2. Never dispose a retired surface. SceneCore may still hold its material.
3. Allocate one surface at a time. `VideoSurfaceTransactions` gives out one ticket for all panes and the curved desktop.
   It is released after the first presentation or a timeout, followed by a settle interval. Batch actions queue. A resize
   of the desktop's video takes it too, for the whole time that it lasts.
4. Guides, axes, origin markers and corner handles take the same ticket through `NativeSurfaceSubmission`.
5. Create, set the texture size, wait, then attach the collider and the producer. `NativeSurfaceLifecycle` refuses any
   other order.
6. Send every mesh through `DeskConnection.tryNativeMeshUpdate`, which paces and limits the uploads.
   `nativeVideoMesh` validates the arrays and uploads independent triangles, because the indexed path faulted.
7. Create popup sheets soon after the start, not when they are needed, but nothing that may never be needed. Reuse
   surfaces across hide, show, pose and source changes, and from one magnifier to the next. Only a size beyond the canvas
   or a projection change allocates a new one.
8. Keep `RendererQueue` running while the app is resumed. SceneCore's renderer in this process never empties its command
   queue by itself, and every native change adds to it. After an update of SceneCore, look for `op=queue-flush` lines
   and for the warning that the queue cannot be flushed.
9. Write a `NativeJournal` line before every native call. After an abort only the lines that already reached logcat
   exist.
10. Make only one instance of a loaded glTF model. Never close the model of a touch layer. Keep a reference to every
    native object that is still in use: SceneCore destroys it when its Java object is garbage collected.
11. Never cancel the load of a glTF model. Where a model has to go, as after each two-hand grab, use `retireOwnedGltf`. It
    destroys the instance first and the model with its materials in a later transaction. The first eight grabs on the headset,
    four of which ended before the image was ready, caused no rejection.

## When it crashes

1. Do not clear logcat. `adb logcat -c` destroys the evidence.
2. Run `python3 scripts/xr-crash-report.py`. It joins the crash buffer, the journal of the crashed process and the wake,
   layout, drag and cursor lines, and writes a report to `.agent-artifacts/crash-reports/`.
3. If the journal has an `op=rejected` line, it gives the reason and the time. The process then usually did not crash:
   search the saved log for it when the picture froze.
4. Compare the journal's times with the fatal signal, not with the later tombstone. For the SplitEngine signatures the
   failure lies between the last two shapes. If the renderer service section of the report has a `Bridge error` line, use
   its time. The section is normally empty, which says nothing about the cause.
5. Add the incident to [crash incidents](history/crash-incidents-2026.md): time, process, build, what the wearer did,
   the last native operations and the report's name. State what the trace does not show. If the signature or its state
   changed, update the table above.

For a gray scene there is no crash report. Read the wake history instead:
`adb shell run-as dev.floatdesk.client cat files/wake-history.log`. `activity create awake=false` is a start that ended
itself. A start whose first `session observed` line says `resumed=false spatial=false` never got its scene.

## Automatic capture on the development computer

Two user services outside this repository keep the evidence during ordinary use. `floatdesk-xr-log.service` streams the
app's log tags and the crash buffer into the host's journal, and replays the crash buffer when adb reconnects.
`floatdesk-xr-crash-watch.service` runs `scripts/watch-xr-crashes.py`, which writes a report for each new crash and keeps
the last 50.
