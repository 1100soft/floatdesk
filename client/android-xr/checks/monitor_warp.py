#!/usr/bin/env python3
"""Exercise production monitor display/input lifecycle with SceneCore value/entity substitutes."""

from kotlin_harness import production, run_check

# SceneCore's Pose and the workspace Pose are both used here, so the latter is renamed.
platform = """
internal object RenderPolicy {var CustomMeshes=true}

internal class Texture { fun close() {}; companion object { suspend fun create(session: Session,path: java.nio.file.Path)=Texture() } }
internal class Surface
internal object SystemClock { var now=0L;fun uptimeMillis()=now }
internal enum class SpatialPointerIcon { DEFAULT,NONE }
internal class SpatialPointerComponent {
    var spatialPointerIcon=SpatialPointerIcon.DEFAULT
    companion object { fun create(session: Session)=SpatialPointerComponent() }
}
internal object NativeMonitorInput {
    fun create(session: Session,listener: (InputEvent)->Unit)=InteractableComponent.create(session,listener)
}
internal data class Vector3(val x: Float, val y: Float, val z: Float) {
    val length get() = kotlin.math.sqrt(x*x+y*y+z*z)
    operator fun plus(other:Vector3) = Vector3(x+other.x,y+other.y,z+other.z)
    operator fun times(scale: Float) = Vector3(x * scale, y * scale, z * scale)
    companion object { val Zero = Vector3(0f,0f,0f) }
}
internal data class Quaternion(val x: Float=0f,val y: Float=0f,val z: Float=0f,val w: Float=1f)
internal data class Pose(val translation: Vector3 = Vector3(0f,0f,0f),val rotation: Quaternion=Quaternion()) { fun compose(other:Pose)=Pose(Vector3(translation.x+other.translation.x,translation.y+other.translation.y,translation.z+other.translation.z),rotation) }
internal enum class Space { PARENT, ACTIVITY }
internal object Log { fun i(tag: String,message: String) {}; fun w(tag: String,message: String,error: Throwable) {} }
internal data class IntSize2d(val width: Int,val height: Int)
internal data class FloatSize2d(val width: Float, val height: Float)
internal data class WorkspacePose(val position: FloatArray=floatArrayOf(.1f,0f,-1f),val rotation: FloatArray=floatArrayOf(0f,0f,0f,1f))
internal fun Pose.toWorkspacePose()=WorkspacePose(floatArrayOf(translation.x,translation.y,translation.z),
    floatArrayOf(rotation.x,rotation.y,rotation.z,rotation.w))
internal data class MonitorPlacement(val physicalWidthM: Float, val physicalHeightM: Float,val pose: WorkspacePose=WorkspacePose(),val pixelWidth: Int=2560,val pixelHeight: Int=1600,val viewCenterU:Float=.5f,val viewCenterV:Float=.5f)
internal class NativeHit(val hitPosition: Vector3,val distance: Float)
internal open class Entity {
    var isDisposed=false
    suspend fun hitTest(origin: Vector3,direction: Vector3): NativeHit? = null
    var colliderAttachments = 0
    var parent: Entity? = null
    @JvmField var enabled = true
    fun setEnabled(value: Boolean) { enabled=value }
    fun isEnabled(includeParents: Boolean=true)=enabled
    var pointer: SpatialPointerComponent? = null
    fun addComponent(value: SpatialPointerComponent): Boolean { pointer=value;value.spatialPointerIcon=SpatialPointerIcon.DEFAULT;return true }
    fun <T:Any> getComponentsOfType(type:Class<T>):List<T> = listOfNotNull(pointer,component).filterIsInstance(type)
    var component: InteractableComponent? = null
    fun addComponent(value: InteractableComponent): Boolean { component=value; colliderAttachments++; return true }
    fun removeComponent(value:SpatialPointerComponent){if(pointer===value)pointer=null}
    fun removeComponent(value: InteractableComponent) { if(component === value) component=null }
    private var opacity = 1f
    private var pose = Pose()
    var disposeCount = 0
    fun dispose() { disposeCount++;check(disposeCount==1);parent=null;enabled=false }
    private var scale = 1f
    fun getAlpha() = opacity
    fun setAlpha(value: Float) { opacity = value }
    fun getPose(space: Space = Space.PARENT) = pose
    fun setPose(value: Pose) { pose = value }
    fun getScale(space: Space = Space.PARENT) = scale
    fun setScale(value: Float) { scale = value }
    fun setScale(value: Vector3) { scale = value.x }
    fun transformVectorTo(v: Vector3,other: Entity) = v
    fun transformPoseTo(p: Pose, other: Entity): Pose {
        val a = p.translation; val b = other.getPose().translation
        val source = getPose().translation
        return Pose(Vector3(a.x+source.x-b.x,a.y+source.y-b.y,a.z+source.z-b.z))
    }
}
internal class Session { val scene = Scene() }
internal class PixelDensity { fun convertPixelsToMeters(v: Float) = v/1000f; fun convertMetersToPixels(v: Float) = v*1000f }
internal class SpatialInputEvent(val origin: Vector3,val direction: Vector3,val source: Int=0,val pointerType: String="LEFT",val action: InputEvent.Action=InputEvent.Action.DOWN,val timestamp: Long=0,val hitPosition: Vector3?=null)
internal class Matrix4(val data: FloatArray) { val inverse get() = this }
internal class InputEvent(val action: Action,val source: Int,val pointerType: String,val timestamp: Long,val origin: Vector3,val direction: Vector3,val hitInfoList: List<HitInfo>) {
    enum class Action { DOWN, UP, CANCEL, MOVE, HOVER_ENTER, HOVER_MOVE, HOVER_EXIT }
    object Source { const val HANDS = 0;const val GAZE_AND_GESTURE=6 }
    class HitInfo(val inputEntity: Entity,val hitPosition: Vector3?,val transform: Matrix4)
}
internal class InteractableComponent(val listener: (InputEvent)->Unit) {
    companion object { fun create(session: Session,listener: (InputEvent)->Unit) = InteractableComponent(listener) }
}
internal class Scene {
    val activitySpace = Entity()
    val perceptionSpace = Entity()
    val entities = mutableListOf<SurfaceEntity>()
    fun getEntitiesOfType(type: Class<SurfaceEntity>) = entities.toList()
}
internal class SurfaceEntity(var shape: Shape): Entity() {
    var pixelDimensions=IntSize2d(0,0);var pixelChanges=0
    fun setSurfacePixelDimensions(value: IntSize2d) { pixelChanges++;pixelDimensions=value }
    private val surface = Surface()
    fun getSurface() = surface
    var primaryAlphaMaskTexture: Texture? = null
    var mediaBlendingMode = MediaBlendingMode.TRANSPARENT
        set(value) {
            if(attached) check(NativeJournal.recent().last().contains("op=blending target=flat")) // The flat surface is Compose's.
            field=value
        }
    var attached=false
    enum class SuperSampling { NONE }
    enum class MediaBlendingMode { TRANSPARENT, OPAQUE }
    interface Shape {
        class Quad(val extents: FloatSize2d): Shape
        class TriangleMesh(val positions: java.nio.FloatBuffer, val texCoords: java.nio.FloatBuffer, val indices: java.nio.IntBuffer? = null)
        class CustomMesh(val mesh: TriangleMesh, val rightEye: TriangleMesh? = null): Shape {val leftEye get()=mesh}
    }
    companion object {
        fun create(session: Session, shape: Shape,pose: Pose=Pose(),parent: Entity?=null,superSampling: SuperSampling=SuperSampling.NONE,mediaBlendingMode:MediaBlendingMode=MediaBlendingMode.TRANSPARENT) = SurfaceEntity(shape).also { it.mediaBlendingMode=mediaBlendingMode;it.attached=true;it.setPose(pose); it.parent=parent; session.scene.entities.add(it) }
    }
}
internal class ScreenPresentation
"""
platform += """
internal class CurvedMonitorInput(var mesh: MonitorMesh,val entity: Entity) {
    fun update(next:MonitorMesh) {mesh=next}
    fun close() { entity.dispose() }
    fun detach() { entity.component=null;entity.enabled=false;entity.parent=null }
    companion object {
        var last: CurvedMonitorInput? = null
        var afterCreate: (() -> Unit)? = null
        suspend fun create(session: Session,parent: Entity,mesh: MonitorMesh,tag: NativeTag=NativeTag("input"),listener: (InputEvent)->Unit): CurvedMonitorInput {
            val entity=Entity(); entity.parent=parent
            entity.addComponent(InteractableComponent.create(session,listener))
            return CurvedMonitorInput(mesh,entity).also { last=it;afterCreate?.invoke() }
        }
    }
}
"""
sources = production(
    "NativeJournal.kt",
    "MonitorMesh.kt",
    "MeshBlocks.kt",
    "MonitorRayHit.kt",
    "VectorMath.kt",
    "ViewProjection.kt",
    "ViewerGeometry.kt",
    "VideoGeometry.kt",
    "BoundedHistory.kt",
    "NativeSurfaceResources.kt",
    "NativeNodeState.kt",
    "NativeVideoSurface.kt",
    "SurfaceInput.kt",
    "MonitorWarp.kt",
    "CanvasPreview.kt",
    "CanvasFit.kt",
    "MonitorInputListener.kt",
    "CurveFocus.kt",
    "DesktopVideoShape.kt",
)
sources += production(
    "SurfaceHit.kt",
    rename={"pose: Pose,": "pose: WorkspacePose,"},
)
sources += production("PoseMath.kt").replace(": Pose", ": WorkspacePose")
sources += production(
    "SubmittedDesktop.kt", rename={"val pose: Pose": "val pose: WorkspacePose"}
)
for namespace in (
    "androidx.xr.runtime.math.",
    "androidx.xr.runtime.",
    "androidx.xr.scenecore.",
    "android.os.",
):
    sources = sources.replace(namespace, "")
checks = """
suspend fun main() {
    val geometry=VideoGeometry(floatArrayOf(0f,0f,0f,1f,0f,0f,0f,1f,0f),floatArrayOf(0f,0f,1f,0f,0f,1f),intArrayOf(2,0,1))
    val triangles=(nativeVideoMesh(geometry) as SurfaceEntity.Shape.CustomMesh).leftEye
    check(triangles.indices==null && triangles.positions.capacity()==9 && triangles.texCoords.capacity()==6)
    for(i in 0 until 9)check(triangles.positions.get(i)==geometry.positions[geometry.indices[i/3]*3+i%3])

    val session = Session(); val root = Entity(); val screen = MonitorPlacement(.8f,.45f)
    val input = SurfaceEntity.create(session,SurfaceEntity.Shape.Quad(FloatSize2d(.8f,.45f)))
    input.parent = root; input.setPose(Pose(Vector3(.1f,0f,-1f))); input.setAlpha(.8f)
    var queueRetirement=true
    val retiring=mutableListOf<()->Unit>()
    val detachedOutputs=mutableListOf<Surface>()
    val warp = MonitorWarp(detachOutput={detachedOutputs.add(it)}) { _,retire -> if(queueRetirement)retiring.add(retire) else retire() }
    val output = warp.attach(session,input.getSurface(),screen)
    check(warp.coordinateParent===root)
    val video = session.scene.entities.single { it.getSurface() === output }
    check(video === input && output === input.getSurface())
    check(input.mediaBlendingMode==SurfaceEntity.MediaBlendingMode.OPAQUE)
    check(input.enabled && input.getAlpha() == .8f)
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,false,false)
    val flatPose=input.getPose();val flatShape=input.shape
    warp.requestPixels(5120 to 3200,screen)
    check(warp.pixelSize==5120 to 3200 && warp.qualitySize==5120 to 3200)
    // The system may have lost the request, so the same one is sent again when it is repeated.
    input.pixelDimensions=IntSize2d(1,1)
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,false,false)
    check(input.pixelDimensions==IntSize2d(1,1))
    warp.requestPixels(5120 to 3200,screen)
    check(input.pixelDimensions==IntSize2d(5120,3200) && input.getPose()==flatPose && input.shape===flatShape)
    warp.requestPixels(null,screen)
    check(input.pixelDimensions==IntSize2d(screen.pixelWidth,screen.pixelHeight))
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,false,false,viewDirection=floatArrayOf(.8f,0f,-1f))
    check(warp.mesh==null && input.getPose()==flatPose && input.shape===flatShape)
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,true,false)
    val stableOutput=warp.outputSurface
    SystemClock.now=1000L
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,true,false,viewDirection=floatArrayOf(.1f,0f,-1f))
    check(warp.mesh!!.focus!=null && warp.outputSurface===stableOutput)
    val stableReference=warp.gazeReference
    SystemClock.now=1100L
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,true,false,viewFocus=floatArrayOf(.8f,.35f))
    check(kotlin.math.abs(warp.mesh!!.focus!![0]-.24f)<.0001f && kotlin.math.abs(warp.mesh!!.focus!![1]-.0675f)<.0001f)
    check(warp.gazeReference===stableReference) // Curvature must not feed its deformation back into gaze targeting.
    val gazeMesh=warp.mesh
    SystemClock.now=1160L
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,true,false,viewFocus=floatArrayOf(.8f,.35f))
    check(warp.mesh===gazeMesh)
    val projected=warp.mesh
    SystemClock.now=1200L
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,true,true,viewDirection=floatArrayOf(-.2f,0f,-1f))
    check(warp.mesh===projected) // Interaction freezes geometry despite changing view direction.
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,true,true,forceUpdate=true,viewDirection=floatArrayOf(-.2f,0f,-1f))
    check(warp.mesh===projected) // Forced canonical synchronization must not move projection focus.
    val curvedVideo=session.scene.entities.last()
    check(curvedVideo !== input && input.shape is SurfaceEntity.Shape.Quad)
    check(curvedVideo.mediaBlendingMode==SurfaceEntity.MediaBlendingMode.OPAQUE)
    check(warp.outputSurface === curvedVideo.getSurface())
    val resizedScreen=screen.copy(physicalWidthM=.96f,physicalHeightM=.54f)
    val heldShape=curvedVideo.shape
    warp.update(session,root,floatArrayOf(0f,0f,0f),resizedScreen,true,true)
    check(curvedVideo.shape===heldShape && !warp.matchesSize(resizedScreen))
    warp.update(session,root,null,resizedScreen,true,true,forceUpdate=true)
    check(curvedVideo.shape!==heldShape && warp.matchesSize(resizedScreen))
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,true,false)
    val curved = curvedVideo.shape as SurfaceEntity.Shape.CustomMesh
    check(curved.mesh.texCoords[1] == 1f)
    check(warp.mesh != null && input.enabled)
    warp.update(session,root,floatArrayOf(.3f,0f,0f),screen,true,true)
    check(curvedVideo.shape === curved && input.enabled)
    warp.update(session,root,floatArrayOf(.3f,0f,0f),screen,true,false)
    check(curvedVideo.shape !== curved && warp.outputSurface === curvedVideo.getSurface())
    warp.update(session,root,floatArrayOf(.3f,0f,0f),screen,false,true)
    check(input.shape is SurfaceEntity.Shape.Quad && warp.mesh == null && curvedVideo.parent == null && warp.outputSurface === output)
    check(curvedVideo.disposeCount == 0 && input.disposeCount == 0)
    warp.update(session,root,floatArrayOf(.3f,0f,0f),screen,true,false)
    val secondCurved=session.scene.entities.last()
    check(secondCurved === curvedVideo && secondCurved.disposeCount==0)
    warp.close(); warp.close()
    check(retiring.size==1 && secondCurved.parent===root && !secondCurved.enabled)
    retiring.single()()
    queueRetirement=false
    check(secondCurved.parent==null && !secondCurved.enabled && secondCurved.disposeCount==0 && input.disposeCount==0)
    check(input.enabled && input.getAlpha() == .8f && input.parent === root)
    session.scene.activitySpace.setPose(Pose(Vector3(.3f,-.5f,1.2f)))
    val events = mutableListOf<SpatialInputEvent>()
    val hovering=mutableListOf<Pair<String,FloatArray?>>()
    val handRays=mutableListOf<Triple<String,Pair<FloatArray,FloatArray>,Boolean>>()
    var oneHandLayout=false
    warp.attach(session,input.getSurface(),screen,PixelDensity(),onEvent={ events.add(it) },
        onHover={ side,point,flat,w,h -> hovering.add(side to flat) },
        onHandRay={ side,ray,press -> handRays.add(Triple(side,ray,press)) },forwardGaze={oneHandLayout})
    val component = input.component!!
    input.setScale(1.785f)
    val ip = input.getPose().translation
    val matrix = Matrix4(floatArrayOf(1f,0f,0f,0f, 0f,1f,0f,0f, 0f,0f,1f,0f, -ip.x,-ip.y,-ip.z,1f))
    fun emit(side: String, action: InputEvent.Action,source:Int=0) {
        component.listener(InputEvent(action,source,side,0,Vector3(0f,0f,1f),Vector3(0f,0f,-1f),
            listOf(InputEvent.HitInfo(input,Vector3((ip.x+(if(side=="LEFT") -.2f else .2f))*1.785f,ip.y*1.785f,ip.z*1.785f),matrix))))
    }
    emit("LEFT",InputEvent.Action.HOVER_ENTER)
    check(hovering.size == 1 && kotlin.math.abs(hovering.last().second!![0]+.2f)<.00001f && events.isEmpty())
    emit("LEFT",InputEvent.Action.HOVER_EXIT)
    check(hovering.last().second == null && events.isEmpty())
    emit("LEFT",InputEvent.Action.DOWN); emit("RIGHT",InputEvent.Action.DOWN)
    emit("LEFT",InputEvent.Action.UP); emit("RIGHT",InputEvent.Action.UP)
    check(events.map { it.pointerType } == listOf("LEFT","RIGHT","LEFT","RIGHT"))
    // An event has the orientation of the root already. Only the scale comes off its ray, however
    // the root lies in the activity space, and a lost hit still leaves the ray.
    root.setScale(2f);root.setPose(Pose(Vector3(5f,6f,7f)))
    component.listener(InputEvent(InputEvent.Action.MOVE,InputEvent.Source.HANDS,"LEFT",0,
        Vector3(.2f,.4f,1f),Vector3(0f,.6f,-.8f),emptyList()))
    val (raySide,ray,press)=handRays.last()
    check(raySide=="LEFT" && !press)
    check(ray.first.contentEquals(floatArrayOf(.1f,.2f,.5f)) && ray.second.contentEquals(floatArrayOf(0f,.3f,-.4f)))
    root.setScale(1f);root.setPose(Pose())
    check(handRays.count{it.third}==2)
    val beforeGazeEvents=events.size
    emit("DEFAULT",InputEvent.Action.HOVER_ENTER,InputEvent.Source.GAZE_AND_GESTURE)
    check(hovering.last().first=="GAZE")
    emit("DEFAULT",InputEvent.Action.DOWN,InputEvent.Source.GAZE_AND_GESTURE)
    emit("DEFAULT",InputEvent.Action.UP,InputEvent.Source.GAZE_AND_GESTURE)
    check(handRays.none{it.first=="GAZE"})
    check(events.size==beforeGazeEvents) // Eye+hand selection cannot arm a custom monitor grab.
    oneHandLayout=true
    emit("DEFAULT",InputEvent.Action.DOWN,InputEvent.Source.GAZE_AND_GESTURE)
    emit("DEFAULT",InputEvent.Action.UP,InputEvent.Source.GAZE_AND_GESTURE)
    check(events.size==beforeGazeEvents+2)
    events.subList(beforeGazeEvents,events.size).clear()
    oneHandLayout=false

    check(input.pointer?.spatialPointerIcon==SpatialPointerIcon.NONE)
    component.listener(InputEvent(InputEvent.Action.CANCEL,InputEvent.Source.GAZE_AND_GESTURE,"DEFAULT",0,Vector3(0f,0f,0f),Vector3(0f,0f,0f),emptyList()))
    check(hovering.last().first=="GAZE" && hovering.last().second==null)


    check(kotlin.math.abs(events[0].hitPosition!!.x+200f) < .001f && kotlin.math.abs(events[1].hitPosition!!.x-200f) < .001f)
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,true,false)
    warp.syncCurvedInput(session)
    val patch=CurvedMonitorInput.last!!
    val retained=warp.outputSurface!!
    val retainedEntity=session.scene.entities.single { it.getSurface()===retained }
    val entityCount=session.scene.entities.size
    repeat(50){
        warp.setVisible(false);warp.syncCurvedInput(session)
        check(!retainedEntity.enabled && !input.enabled)
        warp.setVisible(true);warp.syncCurvedInput(session)
        check(retainedEntity.enabled && !input.enabled && warp.outputSurface===retained)
    }
    check(session.scene.entities.size==entityCount)
    val fixedMesh=warp.mesh;val fixedShape=retainedEntity.shape
    SystemClock.now+=1000L
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,true,false,viewDirection=floatArrayOf(.2f,0f,-1f))
    warp.syncCurvedInput(session)
    check(warp.mesh!==fixedMesh && retainedEntity.shape!==fixedShape && CurvedMonitorInput.last===patch && patch.mesh===warp.mesh)
    check(warp.mesh!!.focus!=null) // View correction uses GPU pixels, not native geometry/model churn.
    val beforeCorrection=warp.mesh
    SystemClock.now+=1000L
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,true,false,viewDirection=floatArrayOf(-.2f,0f,-1f),freezeProjection=false)
    warp.syncCurvedInput(session)
    check(warp.mesh!==beforeCorrection && CurvedMonitorInput.last===patch && patch.mesh===warp.mesh)
    check(patch.entity.parent === root)
    check(input.primaryAlphaMaskTexture == null && input.component == null && !input.enabled)
    check(session.scene.entities.last().enabled)
    val offAxis=MonitorMesh(1.4094946f,.8809341f,floatArrayOf(-.3641987f,-.037884656f,1.4811001f))
    check(offAxis.project(floatArrayOf(-.25f,0f,0f))[2]<0f) // Previously occluded left-middle area lies behind the old flat owner.
    val p=warp.mesh!!.project(floatArrayOf(-.2f,0f,0f))
    patch.entity.component!!.listener(InputEvent(InputEvent.Action.DOWN,0,"LEFT",0,Vector3(0f,0f,1f),Vector3(0f,0f,-1f),
        listOf(InputEvent.HitInfo(input,Vector3(99f,99f,99f),matrix), InputEvent.HitInfo(patch.entity,Vector3((ip.x+p[0])*1.785f,(ip.y+p[1])*1.785f,(ip.z+p[2])*1.785f),matrix))))
    check(events.size == 5 && events.last().hitPosition != null)
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,false,false)
    warp.syncCurvedInput(session)
    check(!patch.entity.enabled && input.primaryAlphaMaskTexture == null && input.component === component && input.enabled)
    SystemClock.now+=1000L
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,true,false,viewDirection=floatArrayOf(.2f,0f,-1f))
    warp.syncCurvedInput(session)
    check(CurvedMonitorInput.last===patch && patch.entity.disposeCount==0 && patch.entity.enabled && patch.entity.parent===root)
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,false,false)
    warp.syncCurvedInput(session)
    warp.close(); check(input.component == null && input.parent === root && input.enabled)
    warp.attach(session,input.getSurface(),screen,PixelDensity(),onEvent={})
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,true,false)
    CurvedMonitorInput.afterCreate={warp.close()}
    warp.syncCurvedInput(session)
    check(CurvedMonitorInput.last!!.entity.parent==null && warp.displayEntity==null)
    check(input.enabled) // Late collider completion must not disable the restored owner.
    CurvedMonitorInput.afterCreate=null
    // An off-center focused desktop can put its flat reference plane beside the eye.
    // Curvature must still track the current eye instead of freezing the previous mesh.
    warp.attach(session,input.getSurface(),screen,PixelDensity(),onEvent={})
    val sideScreen=MonitorPlacement(20f,12f,pose=WorkspacePose(floatArrayOf(-1.2f,0f,-.001f)))
    warp.update(session,root,floatArrayOf(0f,0f,0f),sideScreen,true,false,forceUpdate=true)
    check(kotlin.math.abs(warp.mesh!!.eye[2]-.001f)<.000001f)
    warp.update(session,root,floatArrayOf(0f,.2f,-.01f),sideScreen,true,false,forceUpdate=true)
    check(kotlin.math.abs(warp.mesh!!.eye[1]-.2f)<.000001f && warp.mesh!!.eye[2]<0f)
    val centeredEye=MonitorPlacement(4f,2.4f,pose=WorkspacePose(floatArrayOf(0f,0f,0f)),viewCenterU=.8f)
    warp.update(session,root,floatArrayOf(0f,0f,0f),centeredEye,true,false,forceUpdate=true)
    check(kotlin.math.abs(warp.mesh!!.radius-1.2f)<.00001f && warp.mesh!!.eye.all{it==0f})
    warp.close()
    warp.attach(session,input.getSurface(),screen,PixelDensity(),onEvent={})
    val anchored=MonitorPlacement(20f,12f,viewCenterU=.9f)
    SystemClock.now+=1000
    warp.update(session,root,floatArrayOf(0f,0f,0f),anchored,true,false,viewFocus=floatArrayOf(.2f,.6f))
    val uvBefore=warp.mesh!!.focus!!.let{it[0]/anchored.physicalWidthM to it[1]/anchored.physicalHeightM}
    for(i in 1..10){
        SystemClock.now+=1 // Head-focus update has not elapsed; tiny depth corrections must not reset it.
        val resized=anchored.copy(physicalWidthM=20f*(1f+i*.001f),physicalHeightM=12f*(1f+i*.001f))
        warp.update(session,root,floatArrayOf(0f,0f,0f),resized,true,false)
        val focusNow=warp.mesh!!.focus!!
        check(kotlin.math.abs(focusNow[0]/resized.physicalWidthM-uvBefore.first)<.00001f)
        check(kotlin.math.abs(focusNow[1]/resized.physicalHeightM-uvBefore.second)<.00001f)
    }
    warp.close()
    RenderPolicy.CustomMeshes=false
    val beforeAttachPixels=input.pixelChanges
    warp.attach(session,input.getSurface(),screen,PixelDensity(),onEvent={})
    check(input.pixelChanges==beforeAttachPixels) // No synchronous renderer resize from onSurfaceCreated.
    warp.presentation(floatArrayOf(0f,0f,.4f,1f,.6f,0f,1f,1f),0f)
    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,false,false)
    check(warp.mesh==null && input.shape is SurfaceEntity.Shape.Quad)

    warp.update(session,root,floatArrayOf(0f,0f,0f),screen,true,false)
    val prior=warp.mesh
    val shown=session.scene.entities.single { it.getSurface()===warp.outputSurface }
    val originalPixels=shown.pixelDimensions
    check(originalPixels==IntSize2d(screen.pixelWidth,screen.pixelHeight))
    SystemClock.now+=100
    val larger=screen.copy(physicalWidthM=screen.physicalWidthM*1.2f)
    warp.update(session,root,floatArrayOf(0f,0f,0f),larger,true,false,submitShape={_,_->false})
    check(warp.mesh===prior && !warp.matchesSize(larger))
    val submitted=checkNotNull(warp.submittedGeometry())
    check(submitted.mesh===prior && submitted.width==prior!!.width && submitted.height==prior.height)
    warp.update(session,root,floatArrayOf(0f,0f,0f),larger,true,false,submitShape={ bytes,submit->check(bytes>0);submit();true })
    check(warp.matchesSize(larger) && shown.pixelDimensions==originalPixels)
    // A zoom preview scales the shown canvas without any upload, and the last preview stays until
    // Compose has laid out the final size and the gate has taken the new mesh.
    val beforeZoom=warp.mesh!!;val zoomShape=shown.shape
    val restPose=input.getPose();val restScale=input.getScale()
    val previewPose=Pose(Vector3(.2f,.1f,-1f))
    fun step(target:MonitorPlacement,previewing:Boolean,accept:Boolean=true) {
        SystemClock.now+=100
        warp.update(session,root,floatArrayOf(0f,0f,0f),target,true,false,
            submitShape={_,submit->if(accept)submit();accept},previewing=previewing)
    }
    fun showsPreview()=shown.shape===zoomShape && kotlin.math.abs(shown.getScale()-restScale*1.5f)<1e-5f &&
        kotlin.math.abs(warp.submittedGeometry()!!.width-beforeZoom.width*1.5f)<1e-4f &&
        kotlin.math.abs(warp.submittedGeometry()!!.mesh!!.width-beforeZoom.width*1.5f)<1e-4f
    input.setScale(restScale*1.5f);input.setPose(previewPose)
    step(larger,true)
    check(showsPreview() && warp.submittedGeometry()!!.pose.position[0]==.2f)
    val zoomedScreen=larger.copy(physicalWidthM=larger.physicalWidthM*1.5f,physicalHeightM=larger.physicalHeightM*1.5f)
    step(zoomedScreen,false) // Compose still shows the preview.
    check(showsPreview())
    input.setScale(restScale);input.setPose(restPose)
    step(zoomedScreen,false,accept=false)
    check(showsPreview() && warp.submittedGeometry()!!.pose.position[0]==.2f) // No flash at the old size.
    step(zoomedScreen,false)
    check(shown.shape!==zoomShape && warp.matchesSize(zoomedScreen) && shown.getScale()==restScale)
    check(warp.submittedGeometry()!!.let{it.width==zoomedScreen.physicalWidthM && it.mesh===warp.mesh})
    // A preview that is given up returns to the mesh it had.
    val kept=shown.shape
    input.setScale(restScale*2f);step(zoomedScreen,true)
    check(shown.getScale()==restScale*2f)
    input.setScale(restScale);step(zoomedScreen,false)
    check(shown.shape===kept && shown.getScale()==restScale && warp.submittedGeometry()!!.mesh===warp.mesh)
    // During a pan the canvas follows the image without an upload, whatever the panes in
    // front of it cover. The release makes one exact curve. So does a slide that is too long for one.
    fun slid(u:Float)=zoomedScreen.copy(viewCenterU=u,pose=WorkspacePose(floatArrayOf(.1f-(u-.5f)*zoomedScreen.physicalWidthM,0f,-1f)))
    fun pan(target:MonitorPlacement,panning:Boolean=true,accept:Boolean=true,cutouts:List<VideoCutout> =emptyList()) {
        SystemClock.now+=100
        warp.update(session,root,floatArrayOf(0f,0f,0f),target,true,false,freezeProjection=panning,
            submitShape={_,submit->if(accept)submit();accept},cutouts=cutouts,panning=panning)
    }
    fun middle(target:MonitorPlacement)=warp.submittedGeometry()!!.let{
        val at=it.mesh!!.project(monitorProjectionCenter(it.width,it.height,target.viewCenterU,target.viewCenterV))
        val turned=rotateVector(it.pose.rotation,at[0],at[1],at[2])
        FloatArray(3){axis->it.pose.position[axis]+turned[axis]}
    }
    val home=floatArrayOf(.1f,0f,-1f)
    val still=shown.shape
    pan(slid(.51f))
    check(shown.shape===still && distance(middle(slid(.51f)),home)<.01f)
    fun covered(x:Float)=listOf(foregroundCutout(warp.mesh!!.eye,
        listOf(-.1f to -.1f,.1f to -.1f,.1f to .1f,-.1f to .1f).map{(a,b)->floatArrayOf(x+a,b,0f)})!!)
    fun share(angle:Float)=.5f+angle/(zoomedScreen.physicalWidthM*warp.mesh!!.radiansPerMeter)
    val end=share(.68f)
    for(u in listOf(share(.3f),share(.5f),end)) {
        pan(slid(u),cutouts=covered(u-.5f))
        check(shown.shape===still && distance(middle(slid(u)),home)<.01f){"a held pan at $u made a shape or left its place"}
    }
    val last=covered(end-.5f)
    pan(slid(end),panning=false,accept=false,cutouts=last)
    check(shown.shape===still && distance(middle(slid(end)),home)<.01f){"a refused release moved the image"}
    pan(slid(end),panning=false,cutouts=last)
    check(shown.shape!==still && warp.matchesSize(slid(end)) && distance(middle(slid(end)),home)<.01f){"the release made no exact shape"}
    val released=shown.shape
    pan(slid(end),panning=false,cutouts=last)
    check(shown.shape===released){"the release made a second shape"}
    val back=end-1.05f/(zoomedScreen.physicalWidthM*warp.mesh!!.radiansPerMeter)
    pan(slid(back))
    check(shown.shape!==released && warp.matchesSize(slid(back))){"a slide too long for one curve kept it"}
    val onward=shown.shape
    pan(slid(back+.02f))
    check(shown.shape===onward){"the new curve did not stand in"}
    // A pan that also zooms leaves its preview for a new curve of the size it has reached.
    val grown=slid(back+.02f).let{it.copy(physicalWidthM=it.physicalWidthM*1.2f,physicalHeightM=it.physicalHeightM*1.2f)}
    pan(grown)
    check(shown.shape!==onward && warp.matchesSize(grown)){"the pan went on with a curve of the old size"}
    val finalOutput=checkNotNull(warp.outputSurface)
    warp.noteOutputBound(finalOutput)
    warp.notePresented(finalOutput)
    warp.close()
    check(detachedOutputs.lastOrNull()===finalOutput)
    val journal=NativeJournal.recent()
    check(journal.any{it.contains("pane=desktop") && it.contains("op=create") && it.contains("target=curved")})
    check(journal.indexOfLast{it.contains("op=parent") && it.contains("target=curved attached=false")}>journal.indexOfLast{it.contains("op=create") && it.contains("target=curved")})
    println("Passed: native matrix localization and independent left/right sequences, flat Compose surface/input/alpha/parent preserved, separate curved video and interaction ownership, mode-switch surface restoration, curvature freezes while held, video UVs, cleanup")
}
"""
run_check("MonitorWarpCheck", platform + sources + checks)
