import android.graphics.*;
import android.media.*;
import android.os.SystemClock;
import dev.floatdesk.client.geometry.FocusRect;
import dev.floatdesk.client.media.*;
import dev.floatdesk.client.net.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import kotlin.Unit;

/**
 * The desktop patch passes from one window to the next. Each window sends a single picture, like one
 * that does not change, so a picture that is lost never comes back. An old stream that is slow to end
 * must not keep the next window from appearing.
 */
public final class WindowHandoffSmoke {
 static void paint(VideoCompositor video,int color){var canvas=video.getInput().lockCanvas(null);canvas.drawColor(color);video.getInput().unlockCanvasAndPost(canvas);}
 static boolean appears(ImageReader reader,boolean red){
  long end=SystemClock.uptimeMillis()+1000;
  while(SystemClock.uptimeMillis()<end){try(var image=reader.acquireLatestImage()){
   if(image!=null){var p=VideoCompositorSmoke.pixel(image,32,24);if(red?p[0]>180&&p[2]<60:p[2]>180&&p[0]<60)return true;}
  }SystemClock.sleep(4);}return false;
 }
 static void run(String name,int windows,int stallMs)throws Exception{
  var reader=ImageReader.newInstance(64,48,PixelFormat.RGBA_8888,4);var desktop=new VideoCompositor(64,48);desktop.output(reader.getSurface());paint(desktop,Color.GREEN);
  var ending=new ArrayList<Thread>();int missing=0;
  for(int i=0;i<windows;i++){
   boolean red=i%2==0;var stall=new AtomicInteger();
   var destination=desktop.windowDestination(()->Unit.INSTANCE);var window=new VideoCompositor(64,64);
   window.mirrors(List.of(new VideoMirror(destination.getSurface(),0f,0f,false,0f,pts->{
    if(stall.get()>0)SystemClock.sleep(stall.get());
    destination.getFrame().invoke(pts,new WindowPatch(new FocusRect(.25f,.25f,.75f,.75f),1f,1f));return Unit.INSTANCE;})));
   destination.getSize().invoke(64,64);paint(window,red?Color.RED:Color.BLUE);
   if(!appears(reader,red))missing++;
   if(stallMs>0){stall.set(stallMs);paint(window,red?Color.RED:Color.BLUE);SystemClock.sleep(20);}
   window.mirrors(List.of());window.flushOutputs();destination.getClear().invoke();
   var end=new Thread(window::close);end.start();ending.add(end);
  }
  for(var end:ending)end.join(2000);desktop.close();reader.close();
  if(missing>0)throw new AssertionError(name+": "+missing+" of "+windows+" windows never appeared");
 }
 public static void main(String[] args)throws Exception{
  run("prompt end",12,0);run("slow end",10,400);
  System.out.println("PASS every window appears on the desktop, also while the stream before it is still ending");
 }
}
