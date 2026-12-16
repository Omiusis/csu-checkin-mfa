package campus.air;
import android.graphics.*;
import android.view.*;
import java.io.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=33,qualifiers="zh-rCN-w360dp-h720dp-xhdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class HomeTest {
 @Test public void light() throws Exception {screen(false,false);}
 @Test public void dark() throws Exception {screen(true,false);}
 @Test public void wallpaper() throws Exception {screen(false,true);}
 void screen(boolean dark,boolean photo)throws Exception{
  Home a=Robolectric.buildActivity(Home.class).setup().get();a.prefs.edit().clear().putInt("mode",dark?2:1).commit();
  if(photo){a.photo=Bitmap.createBitmap(360,720,Bitmap.Config.ARGB_8888);Canvas c=new Canvas(a.photo);c.drawColor(0xffb2d3da);Paint p=new Paint();for(int i=0;i<40;i++){p.setColor(0xff234739+i*70000);c.drawCircle(i*11,500+(i*73)%250,180,p);}}
  a.render();View v=a.getWindow().getDecorView();v.measure(View.MeasureSpec.makeMeasureSpec(720,1073741824),View.MeasureSpec.makeMeasureSpec(1440,1073741824));v.layout(0,0,720,1440);
  Bitmap b=Bitmap.createBitmap(720,1440,Bitmap.Config.ARGB_8888);v.draw(new Canvas(b));assertNotEquals(b.getPixel(8,100),b.getPixel(8,1300));File dir=new File("build/reports/ui");dir.mkdirs();try(FileOutputStream f=new FileOutputStream(new File(dir,photo?"photo.png":dark?"dark.png":"light.png"))){assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,f));}
  a.toggle();assertTrue(a.prefs.contains(a.day.toString()));a.toggle();assertFalse(a.prefs.contains(a.day.toString()));
 }
}
