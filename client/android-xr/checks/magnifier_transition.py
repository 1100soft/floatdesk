#!/usr/bin/env python3
"""Verify the magnifier's immutable native-mesh reuse policy."""
from pathlib import Path
import subprocess
import sys
import tempfile
from production_sources import marker

root = Path(__file__).parents[1] / 'app/src/main/java/dev/floatdesk/client'
panel = (root / 'WindowMagnifierPanel.kt').read_text()
assert 'entity.shape=' not in panel.replace(' ', '')
assert 'resources.curvedInput?.entity ?: resources.entity' in panel
assert 'curvedInput?.detach()' in panel
assert 'requested.width/initialScale' in panel and 'requested.height/initialScale' in panel
assert 'requested.width/scale<=canvas.width && requested.height/scale<=canvas.height' in panel
assert panel.count('.updateGeometry(') == 1
assert 'forSphericalAperture' in panel
assert 'transparentFit=sphericalFit' in panel
create = marker(panel,'connection.tryNativeMeshUpdate(uploadBytes,::createSurface)')
settled = marker(panel,'resources.lifecycle.textureSettled()',create)
texture_init = panel[create:settled]
assert 'regionId' not in texture_init
resize_gate = marker(texture_init,'connection.tryNativeMeshUpdate {')
assert marker(texture_init,'if(target.mesh?.planar==false)delay(32)') < resize_gate
marker(texture_init,'setSurfacePixelDimensions',resize_gate)
assert panel.count('setSurfacePixelDimensions') == 1
assert 'if(regionId!=null)connection.deferNativeMeshUpdates()' in panel
assert 'transientSurface && regionId==null' in panel
assert 'resources.authoredSize==authoredSize' in panel
assert 'val authoredSize=savedPaneSize' in panel
source = (root / 'WindowMagnification.kt').read_text()
start = marker(source,'internal fun sameNativePaneExtent(')
end = marker(source,'/** Parent-first traversal', start)
registry = (root / 'SubmittedSurfaces.kt').read_text().split('\n',1)[1].replace('import dev.floatdesk.client.workspace.Pose', '')
code = 'import kotlin.math.abs\n' + registry + '''
internal class Pose
internal class MonitorMesh
internal data class FocusRect(val left:Float,val top:Float,val right:Float,val bottom:Float)
internal data class MagnifiedWindow(val width:Float,val height:Float,val spherical:Boolean)
''' + source[start:end] + '''
fun main() {
    for(curved in listOf(false,true)){
        val pane=MagnifiedWindow(1.2f,.8f,curved)
        check(sameNativePaneExtent(pane,pane.copy()))
        check(sameNativePaneExtent(pane,pane.copy(width=1.201f)))
        check(!sameNativePaneExtent(pane,pane.copy(width=1.5f)))
        check(!sameNativePaneExtent(pane,pane.copy(height=.9f)))
        check(!sameNativePaneExtent(pane,pane.copy(spherical=!curved)))
        check(!sameNativePaneExtent(null,pane))
    }
    var revisions=0
    val registry=SubmittedSurfaces { revisions++ }
    val desktopOwner=Any()
    val replacementOwner=Any()
    val desktop=SubmittedDesktop(Pose(),1f,.8f,null)
    check(registry.desktop(0)==null)
    registry.publishDesktop(0,desktopOwner,desktop)
    registry.publishDesktop(0,replacementOwner,desktop.copy(mesh=MonitorMesh()))
    registry.withdrawDesktop(0,desktopOwner)
    check(registry.desktop(0)?.mesh!=null)
    registry.withdrawDesktop(0,replacementOwner)
    check(registry.desktop(0)==null)
    val owner=Any()
    val geometry=MagnifiedWindow(1f,.8f,true)
    val submitted=SubmittedPane("menu:42:slot",41L,42L,1,2,geometry)
    registry.update(owner,submitted,opaqueContentPresented=false)
    check(registry.cutoutGeometry().isEmpty())
    registry.update(Any(),null,opaqueContentPresented=true)
    check(registry.cutoutGeometry().isEmpty())
    registry.update(owner,submitted,opaqueContentPresented=true)
    check(registry.cutoutGeometry()==listOf(geometry))
    val second=Any()
    val duplicateChild=submitted.copy(key="menu:42:another-slot")
    registry.update(second,duplicateChild,opaqueContentPresented=true)
    check(registry.visiblePanes()==listOf(submitted,duplicateChild))
    registry.withdraw(second)
    check(registry.visiblePanes()==listOf(submitted))
    val withSource=submitted.copy(source=FocusRect(10f,20f,40f,50f),framePts=123L)
    registry.update(owner,withSource,opaqueContentPresented=true)
    check(registry.pane(submitted.key)==withSource)
    val beforeFrame=revisions
    registry.update(owner,withSource.copy(framePts=124L),opaqueContentPresented=true)
    check(revisions==beforeFrame && registry.pane(submitted.key)?.framePts==124L)
    registry.update(owner,withSource.copy(source=FocusRect(20f,20f,50f,50f)),opaqueContentPresented=true)
    check(revisions==beforeFrame+1)
    registry.withdraw(owner)
    check(registry.cutoutGeometry().isEmpty())
    val original=retainedChildSlots(emptyList(),listOf(41L,42L))
    check(original==listOf(41L,42L))
    check(retainedChildSlots(original,listOf(42L,41L))==original)
    check(retainedChildSlots(original,listOf(42L))==listOf(null,42L))
    check(retainedChildSlots(original,listOf(42L,43L))==listOf(43L,42L))
    println("PASS immutable magnifier meshes, reusable extent, and flat/curved separation")
}
'''
lib = Path(sys.argv[1])
stdlib = next(lib.glob('kotlin-stdlib-*.jar'))
with tempfile.TemporaryDirectory(prefix='floatdesk-magnifier-transition-') as temp:
    path = Path(temp) / 'MagnifierTransition.kt'
    path.write_text(code)
    subprocess.run(['java','-cp',str(lib/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                    '-no-stdlib','-no-reflect','-classpath',str(stdlib),'-d',temp,str(path)],check=True)
    subprocess.run(['java','-cp',temp+':'+str(stdlib),'MagnifierTransitionKt'],check=True)
