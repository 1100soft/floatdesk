package dev.floatdesk.client

/** Submitted pane geometry includes the visible aperture in pane coordinates. */
internal data class SubmittedPane(
    val key:String,
    val ownerId:Long,
    val childId:Long?,
    val surfaceGeneration:Int,
    val producerGeneration:Int,
    val geometry:MagnifiedWindow,
)

/** Scene-thread registry. A native owner publishes only after its producer presents. */
internal class SubmittedSurfaces {
    private val presented=mutableMapOf<Any,SubmittedPane>()

    fun update(owner:Any,pane:SubmittedPane?,opaqueContentPresented:Boolean) {
        if(pane==null || !opaqueContentPresented)withdraw(owner)
        else presented[owner]=pane
    }

    fun withdraw(owner:Any) {
        presented.remove(owner)
    }

    fun visiblePanes():List<SubmittedPane> = presented.values.toList()

    fun cutoutGeometry():List<MagnifiedWindow> = presented.values.map{it.geometry}
}
