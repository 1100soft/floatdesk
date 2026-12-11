package dev.floatdesk.client

import dev.floatdesk.client.workspace.Pose

internal data class MouseAimSurface(
    val pose:Pose,
    val width:Float,
    val height:Float,
    val mesh:MonitorMesh?,
    val window:MagnifiedWindow?=null,
)

internal data class MouseAimResult(
    val target:PointerTarget?,
    val contact:FloatArray?=null,
    val path:String="hover",
)

internal class HandMouseAim {
    private data class Anchor(val target:PointerTarget,val hand:FloatArray,val eye:FloatArray,val contact:FloatArray)
    private var anchor:Anchor?=null
    private var anchorAt=0L
    private var releasedAt:Long?=null
    fun releaseDrag(now:Long) { releasedAt=now }

    var side:String?=null
        private set

    fun resolve(
        enabled:Boolean,
        engaged:Boolean,
        mode:PointerMode,
        held:PointerTarget?,
        hands:Map<String,PointerTarget>,
        now:Long,
        units:Float,
        eye:FloatArray?,
        wrist:(String?)->FloatArray?,
        surface:(PointerTarget)->MouseAimSurface?,
        worldContact:(String,PointerTarget)->FloatArray?,
        eventTime:(String?,PointerTarget?)->Long?,
        magnifiedTarget:(Pair<Float,Float>,Long?,String)->PointerTarget?,
    ):MouseAimResult {
        if(!enabled){
            anchor=null
            releasedAt=null
            return MouseAimResult(null)
        }
        if(!engaged){
            if(now-anchorAt>180L)anchor=null
            val release=releasedAt
            val selected=hands.entries.takeIf{mode==PointerMode.HAND}
                ?.filter{(hand,target)->release==null || hand!=side || (eventTime(hand,target) ?: 0L)>release}
                ?.maxByOrNull{(side,target)->eventTime(side,target) ?: 0L}
                ?: return MouseAimResult(null)
            releasedAt=null
            val hand=wrist(selected.key)
            if(hand!=null && eye!=null){
                worldContact(selected.key,selected.value)?.let{contact->
                    anchor=Anchor(selected.value,hand.copyOf(),eye.copyOf(),contact)
                    side=selected.key
                    anchorAt=now
                }
            }
            return MouseAimResult(selected.value)
        }
        val locked=anchor?.takeIf{it.target===held}
        if(locked==null){
            val native=lockedMouseContact(held,hands[side])
            val at=eventTime(side,native)
            val fresh=native?.takeIf{at!=null && now-at<=85L}
            return MouseAimResult(fresh,if(fresh!=null)side?.let{worldContact(it,fresh)} else null,"native")
        }
        val hand=wrist(side) ?: return MouseAimResult(null,path="wrist")
        val active=surface(locked.target) ?: return MouseAimResult(null,path="wrist")
        val gain=distance(locked.eye,locked.contact)/distance(locked.eye,locked.hand).coerceAtLeast(.1f*units)
        val contact=heldWristContact(locked.contact,locked.hand,hand,gain)
        val point=surfaceInputHit(locked.eye to subtract(contact,locked.eye),active.pose,active.width,active.height,active.mesh)
            ?: return MouseAimResult(null,path="wrist")
        val flat=if(active.mesh==null)point else active.mesh.unproject(point) ?: return MouseAimResult(null,path="wrist")
        val u=flat[0]/active.width+.5f
        val v=.5f-flat[1]/active.height
        val window=active.window
        val target=if(window==null)locked.target.copy(u=u,v=v,local=point)
            else magnifiedTarget(magnifierContentPoint(window,u to v),window.id,locked.target.spaceKey)
        return MouseAimResult(target,transformPoint(active.pose,point),"wrist")
    }
}
