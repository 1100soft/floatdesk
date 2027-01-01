import android.graphics.*;
import android.media.*;
import android.os.SystemClock;
import dev.floatdesk.client.media.*;
import dev.floatdesk.client.net.*;
import java.io.*;
import java.net.*;
import java.util.concurrent.atomic.*;
import kotlin.Unit;

/**
 * A window of 200 by 101 pixels, sent with padding, lies on the desktop pixel for pixel. Its rows
 * alternate between black and white, so scaling it by a single row would turn the middle gray. The
 * padding is black next to the desktop's gray, so it would be visible.
 */
public final class WindowPatchSmoke {
 static final int W=320,H=192,X=40,Y=30;
 static int luma(Image image,int x,int y){var p=VideoCompositorSmoke.pixel(image,x,y);return (p[0]+2*p[1]+p[2])/4;}
 static String fault(Image image){
  for(int x:new int[]{0,60,100,140,199})for(int y=0;y<101;y++){
   int value=luma(image,X+x,Y+y);
   if(y%2==0?value<215:value>40)return "row "+y+" column "+x+" is "+value;
  }
  for(int[] at:new int[][]{{X-2,Y+50},{X+201,Y+50},{X+100,Y-2},{X+100,Y+102},{X+204,Y+110}}){
   int value=luma(image,at[0],at[1]);if(value<110 || value>146)return "desktop at "+at[0]+","+at[1]+" is "+value;
  }
  return null;
 }
 static void await(ImageReader reader,String what){
  String last="no picture";long end=SystemClock.uptimeMillis()+5000;
  while(SystemClock.uptimeMillis()<end){try(var image=reader.acquireLatestImage()){
   if(image!=null){last=fault(image);if(last==null)return;}
  }SystemClock.sleep(10);}throw new AssertionError(what+": "+last);
 }
 public static void main(String[] args)throws Exception{
  var server=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));var done=new AtomicBoolean();var error=new AtomicReference<Throwable>();
  var serving=new Thread(()->{try(var socket=server.accept()){
   var input=new DataInputStream(socket.getInputStream());var output=new DataOutputStream(socket.getOutputStream());
   while(!done.get()){
    var b=new byte[input.readInt()];input.readFully(b);
    if(!new org.json.JSONObject(new String(b)).getBoolean("padded"))throw new AssertionError("The client must ask for padded frames");
    byte[] header=new org.json.JSONObject().put("windowId",42).put("width",208).put("height",128).put("contentWidth",200).put("contentHeight",101)
     .put("sourceX",X).put("sourceY",Y).put("sourceWidth",200).put("sourceHeight",101).put("bytes",WindowPatchFixture.DATA.length).toString().getBytes();
    output.writeInt(header.length);output.write(header);output.write(WindowPatchFixture.DATA);output.flush();Thread.sleep(30);
   }
  }catch(Throwable e){if(!done.get())error.set(e);}});serving.start();
  var reader=ImageReader.newInstance(W,H,PixelFormat.RGBA_8888,4);var video=new VideoCompositor(W,H);video.output(reader.getSurface());
  var canvas=video.getInput().lockCanvas(null);canvas.drawColor(Color.rgb(128,128,128));video.getInput().unlockCanvasAndPost(canvas);
  var destination=video.windowDestination(()->Unit.INSTANCE);
  var window=new DesktopWindow(42,X,Y,200,101,false,null,false,false);
  var worker=new WindowVideo(new InetSocketAddress("127.0.0.1",server.getLocalPort()),123,42,()->30,video,message->{error.set(new AssertionError(message));return Unit.INSTANCE;},destination.getSurface(),(pts,meta)->{
   destination.getSize().invoke(meta.optInt("width"),meta.optInt("height"));
   destination.getFrame().invoke(pts,WindowCaptureLayout.Companion.parse(42,window,meta).onDesktop(new int[]{0,0,W,H}));return Unit.INSTANCE;},false);
  try{
   await(reader,"patch");video.sharpen(1.5f);await(reader,"sharpened patch");
   if(error.get()!=null)throw new AssertionError(error.get());
   System.out.println("PASS a window with an odd height keeps every row, and its padding stays hidden");
  }finally{done.set(true);worker.close();server.close();serving.join(1500);video.close();reader.close();}
 }
}
