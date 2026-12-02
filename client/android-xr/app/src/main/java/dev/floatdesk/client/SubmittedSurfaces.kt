package dev.floatdesk.client

/** Submitted pane geometry includes the visible aperture in pane coordinates. */
internal data class SubmittedPane(
    val key:String,
    val ownerId:Long,
    val childId:Long?,
    val surfaceGeneration:Int,
    val producerGeneration:Int,
    val geometry:MagnifiedWindow,
    val source:FocusRect?=null,
    val framePts:Long?=null,
)

/** Scene-thread registry. A native owner publishes only after its producer presents. */
internal class SubmittedSurfaces(private val onGeometryChanged:()->Unit={}) {
    private val presented=mutableMapOf<Any,SubmittedPane>()

    fun update(owner:Any,pane:SubmittedPane?,opaqueContentPresented:Boolean) {
        if(pane==null || !opaqueContentPresented)withdraw(owner)
        else {
            val previous=presented.put(owner,pane)
            if(previous?.copy(framePts=pane.framePts)!=pane)onGeometryChanged()
        }
    }

    fun withdraw(owner:Any) {
        if(presented.remove(owner)!=null)onGeometryChanged()
    }

    fun pane(key:String):SubmittedPane? = presented.values.firstOrNull{it.key==key}

    fun visiblePanes():List<SubmittedPane> = presented.values.toList()

    fun cutoutGeometry():List<MagnifiedWindow> = presented.values.map{it.geometry}
}
