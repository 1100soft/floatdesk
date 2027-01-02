#!/usr/bin/env python3
"""Load, repair, migrate and save real workspace files, including damaged ones and failed writes."""

from kotlin_harness import android_json, production, run_check

from pathlib import Path
import tempfile

code = (
    production(
        "MonitorMesh.kt",
        "MeshBlocks.kt",
        "ViewProjection.kt",
        "ViewerGeometry.kt",
        "VideoGeometry.kt",
        "PinchPolicy.kt",
        "ViewGestureSettings.kt",
        "PoseMath.kt",
        "VectorMath.kt",
        "WorkspaceModel.kt",
        "DeskLayout.kt",
        "WorkspacePlacement.kt",
        "ViewLayers.kt",
        "OriginTransforms.kt",
        "LayoutRecords.kt",
        "LayoutRecordJson.kt",
        "LayoutSnapshot.kt",
        "WorkspaceJson.kt",
        "WorkspaceMigration.kt",
        "WorkspaceStore.kt",
        "RoomPlacement.kt",
    )
    + r'''
import java.io.File
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
internal object Log {
    val warnings=mutableListOf<String>()
    fun i(tag:String,message:String)=0
    fun w(tag:String,message:String,error:Throwable?=null):Int{warnings.add(message);return 0}
}
private fun near(a:Float,b:Float)=kotlin.math.abs(a-b)<.0001f
private fun screen(id:String,x:Float,width:Float=1.2f)=MonitorPlacement("monitor-$id",id,
    Pose(floatArrayOf(x,.1f,-.4f)),width,width*.5f,0f,1920,960,60)
private fun pane(id:String,x:Float)=FixedMagnifierPlacement(id,Pose(floatArrayOf(x,.2f,.1f)),.5f,.3f)
private val saved=WorkspaceFile(schemaVersion=2,layoutOrigin=Pose(),
    layouts=mutableMapOf("Desk" to mutableListOf(screen("a",0f),screen("b",1.5f,.9f))),
    fixedMagnifiers=listOf(pane("left",-.6f),pane("right",.6f)),wakeMac="aa:bb",handMouse=true,
    nearestDistanceM=.8f,farthestDistanceM=1.7f)

/** One workspace directory with a saved layout, whose files a test then edits. */
private class Desk(root:File,name:String) {
    val folder=File(root,name).also{it.mkdirs()}
    val file=File(folder,"workspace.json")
    val history=File(folder,"layout-history.json")
    init { WorkspaceStore(file).apply{recordLayout(saved,"initial")} }
    fun edit(change:(JSONObject)->Unit)=JSONObject(file.readText()).also(change).let{file.writeText(it.toString())}
    fun screens(json:JSONObject)=json.getJSONObject("layouts").getJSONArray("Desk")
    fun open()=WorkspaceStore(file)
    fun archives()=folder.listFiles()!!.map{it.name}.filter{".v1" in it}.sorted()
}
/** Compare with what an undamaged file loads, since loading seats the origin. */
private fun sameAs(expected:WorkspaceFile,actual:WorkspaceFile) {
    check(expected.toLayoutRecords().samePlacement(actual.toLayoutRecords())) {"placement changed"}
    check(actual.wakeMac=="aa:bb"&&actual.handMouse) {"settings changed"}
    check(near(actual.nearestDistanceM,.8f)&&near(actual.farthestDistanceM,1.7f))
}
private fun replaceRow(rows:JSONArray,index:Int,value:Any?):JSONArray=
    JSONArray((0 until rows.length()).map{if(it==index)value else rows.opt(it)})

fun main() {
    val root=kotlin.io.path.createTempDirectory("workspace-store").toFile()
    try {
        val intact=Desk(root,"intact").open().load()
        check(intact.layouts["Desk"]!!.size==2&&intact.fixedMagnifiers.size==2)
        Desk(root,"round-trip").run{open().run{save(load())};sameAs(intact,open().load());check(archives().isEmpty())}

        // Pan, zoom and gaze settings are kept. Older files get the defaults, and bad values their range.
        Desk(root,"view-gestures").run {
            val chosen=ViewGestureSettings(false,40f,1.5f,true,.5f,true,true,false,false,false)
            check(open().load().viewGestures==ViewGestureSettings())
            open().run{save(load().copy(viewGestures=chosen))}
            check(open().load().viewGestures==chosen)
            edit{it.getJSONObject("view_gestures").put("gaze_check_degrees",500).put("pan_speed_factor","fast").apply{remove("push_to_zoom_in");remove("zoom_with_index");remove("gaze_check_palm");remove("gaze_check_aim");remove("gaze_check_fist");remove("ring_pinch")}}
            check(open().load().viewGestures==chosen.copy(gazeCheckDegrees=60f,panSpeed=1f,pushToZoomIn=false,zoomWithIndex=false,gazeCheckPalm=true,gazeCheckAim=true,ringPinch=true,gazeCheckFist=true))
        }

        // The ring finger has a key of its own, because older versions accept only four distances.
        Desk(root,"pinches").run {
            val chosen=PinchThresholds(11f,12f,13f,14f,28f,24f)
            open().run{save(load().copy(pinchThresholds=chosen))}
            check(open().load().pinchThresholds==chosen)
            edit{check(it.getJSONArray("pinch_thresholds_mm").length()==4);it.remove("ring_pinch_thresholds_mm")}
            check(open().load().pinchThresholds==PinchThresholds(11f,12f,13f,14f))
            edit{it.put("ring_pinch_thresholds_mm",JSONArray(listOf(-1,20)))}
            check(open().load().pinchThresholds==PinchThresholds(11f,12f,13f,14f))
            edit{it.put("pinch_thresholds_mm",JSONArray(listOf(1,2))).put("ring_pinch_thresholds_mm",JSONArray(listOf(28,24)))}
            check(open().load().pinchThresholds==PinchThresholds(leftRingMm=28f,rightRingMm=24f))
        }

        // A null row costs that row. The other rows, the settings and the next save keep the rest.
        Desk(root,"null-row").run {
            edit{it.getJSONObject("layouts").put("Desk",screens(it).put(JSONObject.NULL))}
            val store=open()
            sameAs(intact,store.load())
            store.save(store.load())
            sameAs(intact,open().load())
            check(archives().isEmpty())
        }
        Desk(root,"lost-row").run {
            edit{it.getJSONObject("layouts").put("Desk",replaceRow(screens(it),1,JSONObject.NULL))}
            val store=open();store.save(store.load())
            val left=open().load()
            check(left.layouts["Desk"]!!.map{it.hostSourceId}==listOf("a"))
            check(near(left.layouts["Desk"]!![0].physicalWidthM,intact.layouts["Desk"]!![0].physicalWidthM))
            check(left.fixedMagnifiers.size==2&&left.wakeMac=="aa:bb")
        }
        // A bad number costs that field, and must not make every later save fail.
        Desk(root,"bad-number").run {
            edit{it.put("sharpening",JSONObject.NULL)
                screens(it).getJSONObject(0).put("curvature","NaN").put("physical_width_m","wide")
                it.getJSONObject("control").getJSONObject("pose_in_workspace").put("position",JSONArray(listOf(0,"NaN",0)))}
            val store=open();sameAs(intact,store.load());store.save(store.load())
            sameAs(intact,open().load())
            check(Log.warnings.isEmpty()) {Log.warnings}
        }
        // One bad record falls back to the pose saved beside it. The others keep their records.
        for(damage in listOf<(JSONObject)->Unit>(
            {it.getJSONObject("desktops").getJSONArray("Desk").getJSONObject(1).put("width",-1)},
            {it.getJSONObject("desktops").put("Desk",JSONObject())},
            {it.put("magnifiers",replaceRow(it.getJSONArray("magnifiers"),0,JSONObject.NULL))},
            {it.remove("control")},
            {it.remove("panels")},
        )) Desk(root,"record").run {
            edit{damage(it.getJSONObject("layout_records"))}
            val store=open();sameAs(intact,store.load());store.save(store.load());sameAs(intact,open().load())
        }
        Desk(root,"no-records").run {
            edit{it.put("layout_records","lost")}
            val decoded=decodeWorkspace(JSONObject(file.readText()))
            val expected=decoded.copy(layoutOrigin=Pose(),referenceUnitsPerMeter=1f)
                .withLayoutRecords(decoded.toLayoutRecords()).seatOrigin(Pose(),1f,1f)
            sameAs(expected,open().load())
        }

        // A layout with no valid monitor rows still retains unrelated settings and panes.
        Desk(root,"all-null").run {
            edit{it.getJSONObject("layouts").put("Desk",JSONArray(listOf(JSONObject.NULL)))}
            val store=open();val loaded=store.load()
            check(loaded.layouts["Desk"]!!.isEmpty()&&loaded.wakeMac=="aa:bb")
            check(loaded.fixedMagnifiers.size==2)
            store.save(loaded);check(open().load().wakeMac=="aa:bb")
        }
        // A record with a bad width retains its independent authored height.
        Desk(root,"one-field").run {
            edit {
                val record=it.getJSONObject("layout_records").getJSONObject("desktops")
                    .getJSONArray("Desk").getJSONObject(1)
                record.put("width",-1).put("height",.42)
            }
            val store=open();val loaded=store.load()
            check(near(loaded.toLayoutRecords().desktops.getValue("Desk")[1].height,.42f))
            check(near(loaded.layouts["Desk"]!![1].physicalWidthM,intact.layouts["Desk"]!![1].physicalWidthM))
            store.save(loaded)
            check(near(open().load().toLayoutRecords().desktops.getValue("Desk")[1].height,.42f))
        }
        // A damaged slot preview cannot erase valid peer slots.
        Desk(root,"slots").run {
            val store=open();val loaded=store.load()
            store.saveLayoutSlot(0,loaded,floatArrayOf(1f,2f,3f,4f))
            store.saveLayoutSlot(1,loaded,floatArrayOf(5f,6f,7f,8f))
            val slots=File(folder,"saved-layouts.json")
            slots.writeText(JSONObject(slots.readText()).also {
                it.getJSONObject("0").put("map",JSONArray(listOf("NaN")))
            }.toString())
            val again=open()
            check(again.layoutPreviews()[0]==null&&again.layoutPreviews()[1]!!.contentEquals(floatArrayOf(5f,6f,7f,8f)))
            val blocker=File(folder,"saved-layouts.json.tmp").also{it.mkdirs()}
            val before=slots.readText()
            again.saveLayoutSlot(1,loaded,floatArrayOf(9f))
            check(slots.readText()==before&&again.layoutPreviews()[1]!!.size==4)
            blocker.delete()
            again.saveLayoutSlot(1,loaded,floatArrayOf(9f))
            check(open().layoutPreviews()[1]!!.contentEquals(floatArrayOf(9f)))
        }

        // Damaged history never reaches the workspace, and undo works again after the next edit.
        for((index,text) in listOf("""{"schema_version":2,"entries":{},"index":0}""","{\"entries\":[",
            """{"schema_version":2,"entries":[null,{"layout":7}],"index":"x"}""").withIndex()) Desk(root,"history-$index").run {
            history.writeText(text)
            val store=open();val loaded=store.load()
            sameAs(intact,loaded)
            if(index<2)check(!history.exists()&&File(folder,"layout-history.v1.json").readText()==text)
            store.save(loaded)
            sameAs(intact,open().load())
            store.recordLayout(loaded,"first")
            val moved=loaded.copy(fixedMagnifiers=listOf(pane("left",-.9f)))
            store.recordLayout(moved,"second")
            check(store.stepLayout(moved,-1)!!.fixedMagnifiers.size==2)
            check(archives()==if(index<2)listOf("layout-history.v1.json") else emptyList<String>())
            if(index<2)check(File(folder,"layout-history.v1.json").readText()==text)
        }
        // Good entries survive a bad one between them, with the current entry still selected.
        Desk(root,"history-row").run {
            val store=open();val loaded=store.load()
            store.recordLayout(loaded.copy(fixedMagnifiers=listOf(pane("left",-.9f))),"second")
            val json=JSONObject(history.readText());val rows=json.getJSONArray("entries")
            history.writeText(json.put("entries",JSONArray(listOf(rows.opt(0),JSONObject.NULL,rows.opt(1)))).put("index",2).toString())
            val again=open();check(again.stepLayout(again.load(),-1)!!.fixedMagnifiers.size==2)
        }

        // An unusable file is archived before the first save replaces it, under a free name.
        for((index,text) in listOf("{\"layouts\":","","[1,2]").withIndex()) Desk(root,"unusable-$index").run {
            file.writeText(text);File(folder,"workspace.v1.json").writeText("older")
            val store=open();val loaded=store.load()
            check(loaded.layouts.isEmpty()&&file.readText()==text)
            store.save(loaded.copy(wakeMac="new"));store.save(loaded.copy(wakeMac="newer"))
            check(File(folder,"workspace.v1.json").readText()=="older")
            check(File(folder,"workspace.v1.1.json").readText()==text)
            check(archives().size==2&&open().load().wakeMac=="newer")
        }

        // A direct save must also protect an unreadable file, even before load.
        Desk(root,"direct-save").run {
            file.writeText("broken")
            open().save(saved)
            check(File(folder,"workspace.v1.json").readText()=="broken")
            sameAs(intact,open().load())
        }

        // A failed save is logged and leaves the previous file. The history failing alone still saves.
        Desk(root,"failed-save").run {
            Log.warnings.clear()
            val store=open();val loaded=store.load();val before=file.readText()
            val invalid=loaded.copy(fixedMagnifiers=listOf(pane("left",Float.NaN)))
            store.save(invalid);store.recordLayout(invalid,"invalid");check(store.hasPlacementChange(invalid))
            check(file.readText()==before&&Log.warnings.size>=2)
            val blocker=File(folder,"workspace.json.tmp").also{it.mkdirs()}
            store.save(loaded.copy(wakeMac="blocked"));check(file.readText()==before)
            blocker.delete();store.save(loaded.copy(wakeMac="saved"));check(open().load().wakeMac=="saved")
            val historyBlocker=File(folder,"layout-history.json.tmp").also{it.mkdirs()}
            store.recordLayout(loaded.copy(fixedMagnifiers=emptyList()),"without history")
            check(open().load().fixedMagnifiers.isEmpty())
            historyBlocker.delete()
            val noPanes=loaded.copy(fixedMagnifiers=emptyList())
            store.recordLayout(noPanes,"retry history")
            check(store.stepLayout(noPanes,-1)!!.fixedMagnifiers.size==2)
        }

        // Missing history index must not select the most recent entry implicitly.
        Desk(root,"missing-index").run {
            history.writeText(JSONObject(history.readText()).also{it.remove("index")}.toString())
            val store=open()
            check(store.hasPlacementChange(store.load()))
            check(store.stepLayout(store.load(),-1)==null)
        }
        // Session-only viewer pose and units never appear on disk.
        Desk(root,"viewer").run {
            val store=open()
            store.viewerReference=Pose(floatArrayOf(20f,30f,40f))
            store.viewerUnitsPerMeter=3f
            store.save(store.load())
            val json=JSONObject(file.readText())
            check(!json.has("viewer_reference")&&!json.has("viewer_units_per_meter")&&!json.has("layout_origin"))
            sameAs(intact,open().load())
        }
        // Schema 1: tracking-space poses beside the origin and units they were relative to.
        Desk(root,"schema-1").run {
            file.writeText("""{"schema_version":1,"layout_origin":{"position":[1,2,3],"rotation":[0,0,0,1]},
                "viewer_units_per_meter":2,"magnify_window":true,"mouse_gestures":true,"interaction_mode":"MOUSE",
                "layouts":{"Desk":[{"logical_monitor_uuid":"monitor-a","host_source_id":"a","physical_width_m":2,
                "physical_height_m":1,"pixel_width":2,"pixel_height":1,
                "pose_in_workspace":{"position":[3,2,3],"rotation":[0,0,0,1]}}]}}""")
            edit{it.put("unknown_future_key","keep")}
            history.delete()
            val loaded=open().load();val desk=loaded.toLayoutRecords().desktops.getValue("Desk")[0]
            check(near(loaded.layouts["Desk"]!![0].physicalWidthM,1f))
            check(near(desk.eyeOffset[0]*loaded.farthestDistanceM,1f)) // Two units are one meter.
            check(loaded.gazeToFocus&&loaded.handMouse&&loaded.legacyDistances&&loaded.farthestDistanceM==1.5f)
            val json=JSONObject(file.readText())
            check(json.getInt("schema_version")==2&&json.has("layout_records")&&!json.has("layout_origin"))
            check(json.getString("unknown_future_key")=="keep")
            check(!json.has("viewer_units_per_meter")&&!json.has("farthest_distance_m"))
            check(open().load().toLayoutRecords().samePlacement(loaded.toLayoutRecords()))
            check(loaded.magnifyFocused) // A file from before the switch keeps following.
            val store=open();store.save(store.load().copy(magnifyFocused=false))
            check(!open().load().magnifyFocused)
        }
        // The place in the room is kept beside the workspace, and may be lost.
        Desk(root,"room").run {
            check(open().loadRoomPlacement()==null)
            val place=RoomPlacement(Pose(floatArrayOf(.1f,-.2f,-3f),floatArrayOf(0f,.6f,0f,.8f)),RoomClock(5_000_000_000,1_767_000_000_000))
            open().saveRoomPlacement(place)
            check(open().loadRoomPlacement()!!.run{origin.nearlyAt(place.origin) && clock==place.clock})
            sameAs(intact,open().load())
            File(folder,"room-origin.json").writeText("{\"origin\":[1,2]}")
            check(open().loadRoomPlacement()==null)
        }
        // A saved focus crop is replaced by the authored desktop from history.
        Desk(root,"focused").run {
            edit{screens(it).getJSONObject(0).put("view_center_u",.8)
                it.getJSONObject("layout_records").getJSONObject("desktops").getJSONArray("Desk").getJSONObject(0).put("width",3)}
            val loaded=open().load();sameAs(intact,loaded);check(loaded.layouts["Desk"]!![0].viewCenterU==.5f)
        }
        // The first "reset desktop size" lost the authored size. Only its direct result is repaired.
        Desk(root,"resized").run {
            val store=open();val loaded=store.load();val rows=loaded.layouts["Desk"]!!
            val fitted=loaded.copy(layouts=mutableMapOf("Desk" to mutableListOf(rows[0].copy(physicalWidthM=3f),rows[1])))
            store.recordLayout(fitted,"reset desktop size")
            sameAs(intact,open().load());sameAs(intact,open().load())
            check(JSONObject(history.readText()).getJSONArray("entries").length()==3)
        }
        println("Passed: damaged rows, fields, records, history and files; archives; failed saves; schema 1; focus and resize repairs")
    } finally {root.deleteRecursively()}
}
'''
)
with tempfile.TemporaryDirectory(prefix="floatdesk-android-json-") as directory:
    run_check(
        "WorkspaceStoreCheck", code, classpath=(str(android_json(Path(directory))),)
    )
