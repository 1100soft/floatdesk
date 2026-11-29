package dev.floatdesk.client.workspace

/** Offset from the seat and dimensions divided by the object's policy layer distance. */
internal data class LayoutRecord(
    val id:String,
    val depthFraction:Float,
    val eyeOffset:List<Float>,
    val rotation:List<Float>,
    val width:Float,
    val height:Float,
) {
    fun resolve(seat:LayoutSeat,nearest:Float,farthest:Float):LocalLayoutPlacement {
        val eye=seat.position(farthest)
        val distance=ViewLayers.distance(depthFraction,nearest,farthest)
        return LocalLayoutPlacement(
            Pose(FloatArray(3){eye[it]+eyeOffset[it]*distance},rotation.toFloatArray()),
            width*distance,height*distance,
        )
    }
}

internal data class LocalLayoutPlacement(val pose:Pose,val widthM:Float,val heightM:Float) {
    fun record(id:String,depthFraction:Float,seat:LayoutSeat,nearest:Float,farthest:Float):LayoutRecord {
        val eye=seat.position(farthest)
        val distance=ViewLayers.distance(depthFraction,nearest,farthest)
        return LayoutRecord(id,depthFraction,List(3){(pose.position[it]-eye[it])/distance},
            pose.rotation.toList(),widthM/distance,heightM/distance)
    }
}

internal data class LayoutRecords(
    val seat:LayoutSeat,
    val desktops:Map<String,List<LayoutRecord>>,
    val control:LayoutRecord,
    val magnifiers:List<LayoutRecord>,
    val panels:List<LayoutRecord>,
    val reference:LayoutRecord?,
)

/** Convert v1 placement without using the saved viewer's position or orientation. */
internal fun WorkspaceFile.toLayoutRecords():LayoutRecords {
    val seat=layoutSeat
    val origin=layoutOrigin ?: layouts[activeLayout]?.firstOrNull()?.pose ?: Pose()
    val units=referenceUnitsPerMeter?.takeIf{it.isFinite() && it>0f} ?: 1f
    val toLocal=originTransform(origin,Pose())
    fun migrate(id:String,layer:Float,pose:Pose,width:Float,height:Float):LayoutRecord =
        LocalLayoutPlacement(pose,width,height).record(id,layer,seat,nearestDistanceM,farthestDistanceM)
    fun rootPose(pose:Pose):Pose {
        val local=toLocal(pose)
        return local.copy(position=FloatArray(3){local.position[it]/units})
    }
    fun support(row:FixedMagnifierPlacement,layer:Float) =
        migrate(row.id,layer,row.pose,row.widthM,row.heightM)
    return LayoutRecords(
        seat,
        layouts.mapValues{(_,screens)->screens.map{screen->
            migrate(screen.logicalMonitorUuid,1f,rootPose(screen.pose),
                screen.physicalWidthM/units,screen.physicalHeightM/units)
        }},
        migrate("control",.25f,rootPose(control.pose),control.widthM,control.heightM),
        fixedMagnifiers.map{support(it,.75f)},
        systemPanels.map{support(it,.5f)},
        referencePlacement?.let{support(it,.75f)},
    )
}

/** Adapt records to the existing runtime until its placement paths consume them directly. */
internal fun WorkspaceFile.withLayoutRecords(records:LayoutRecords):WorkspaceFile {
    val origin=layoutOrigin ?: layouts[activeLayout]?.firstOrNull()?.pose ?: Pose()
    val units=referenceUnitsPerMeter?.takeIf{it.isFinite() && it>0f} ?: 1f
    val toRoot=originTransform(Pose(),origin)
    fun resolve(record:LayoutRecord)=record.resolve(records.seat,nearestDistanceM,farthestDistanceM)
    fun rootPose(pose:Pose)=toRoot(pose.copy(position=FloatArray(3){pose.position[it]*units}))
    fun support(row:FixedMagnifierPlacement,record:LayoutRecord):FixedMagnifierPlacement {
        val local=resolve(record)
        return row.copy(pose=local.pose,widthM=local.widthM,heightM=local.heightM)
    }
    val controls=resolve(records.control)
    return copy(
        layoutSeat=records.seat,
        layouts=layouts.mapValues{(name,screens)->
            val byId=records.desktops[name].orEmpty().associateBy{it.id}
            screens.map{screen->
                val record=byId[screen.logicalMonitorUuid] ?: return@map screen
                val local=resolve(record)
                screen.copy(pose=rootPose(local.pose),physicalWidthM=local.widthM*units,
                    physicalHeightM=local.heightM*units)
            }.toMutableList()
        }.toMutableMap(),
        control=control.copy(pose=rootPose(controls.pose),widthM=controls.widthM,heightM=controls.heightM),
        fixedMagnifiers=fixedMagnifiers.map{row->records.magnifiers.firstOrNull{it.id==row.id}?.let{support(row,it)} ?: row},
        systemPanels=systemPanels.map{row->records.panels.firstOrNull{it.id==row.id}?.let{support(row,it)} ?: row},
        referencePlacement=referencePlacement?.let{row->records.reference?.let{support(row,it)} ?: row},
    )
}
