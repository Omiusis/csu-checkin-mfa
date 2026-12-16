package campus.air;

import android.app.*;
import android.content.*;
import android.content.res.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.provider.AlarmClock;
import android.view.*;
import android.widget.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

public class Home extends Activity {
 static final ExecutorService IO=Executors.newSingleThreadExecutor();
 SharedPreferences prefs;
 Bitmap photo;
 boolean night;
 int ink,sub,accent;
 LocalDate day;
 static final ZoneId Z=ZoneId.of("Asia/Shanghai");
 final Handler handler=new Handler(Looper.getMainLooper());
 final Runnable refresh=()->{render(); schedule();};
 void schedule(){handler.removeCallbacks(refresh); handler.postDelayed(refresh,Math.max(1000,Duration.between(ZonedDateTime.now(Z),day.plusDays(1).atStartOfDay(Z)).toMillis()+100));}
 protected void onResume(){super.onResume(); if(!LocalDate.now(Z).equals(day))render();schedule();}
 protected void onPause(){handler.removeCallbacks(refresh);super.onPause();}
 public void onCreate(Bundle state){
  super.onCreate(state); prefs=getSharedPreferences("air",MODE_PRIVATE);
  Window w=getWindow(); w.setStatusBarColor(0);w.setNavigationBarColor(0);
  if(Build.VERSION.SDK_INT>=30)w.setDecorFitsSystemWindows(false);
  render(); IO.execute(()->{Bitmap saved=Photo.load(getApplicationContext());if(saved!=null) showPhoto(saved);});
 }
 int dp(int v){return Math.round(v*getResources().getDisplayMetrics().density);}
 LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
 void add(LinearLayout parent,View v,int top){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(top);parent.addView(v,p);}
 TextView label(String s,int size,int color,boolean bold){TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(color);v.setTypeface(Typeface.create(bold?"sans-serif-medium":"sans-serif",Typeface.NORMAL));v.setIncludeFontPadding(false);v.setGravity(Gravity.CENTER_VERTICAL);return v;}
 TextView button(String text,int style,Runnable click){
  TextView t=label(text,15,style==1?Color.WHITE:ink,true);t.setGravity(Gravity.CENTER);t.setMinHeight(dp(50));t.setPadding(dp(6),dp(6),dp(6),dp(6));
  int[] colors=style==1?new int[]{0xffaf5065,0xff952e45,0xff812238}:night?new int[]{0x704e5668,0x99252b38}:new int[]{0xf5ffffff,0xbad9e4f2};
  GradientDrawable bg=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,colors);bg.setCornerRadius(dp(26));bg.setStroke(dp(1),style==1?0x65ffe3df:0x99ffffff);
  t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x338c6677),bg,null));t.setFocusable(true);t.setOnClickListener(v->click.run());return t;
 }
 Pane panel(int kind){Pane p=new Pane(this,night,kind,photo);int d=dp(kind==2?8:20);p.setPadding(d,d,d,d);return p;}
 void render(){
  day=LocalDate.now(Z); boolean done=prefs.contains(day.toString());
  int mode=prefs.getInt("mode",0);night=mode==2||mode==0&&(getResources().getConfiguration().uiMode&48)==32;
  ink=night?0xfff2f5fa:0xff19283b;sub=night?0xffd6e1ef:0xff435369;accent=night?0xffffc1c9:0xff8b293f;
  FrameLayout root=new FrameLayout(this);
  root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,night?new int[]{0xff102738,0xff27364e,0xff392334}:new int[]{0xfff9e7df,0xffd9e2fa,0xffc1e8e0}));
  if(photo!=null){ImageView im=new ImageView(this);im.setImageBitmap(photo);im.setScaleType(ImageView.ScaleType.CENTER_CROP);im.setColorFilter(night?0x82081724:0x67ffffff,PorterDuff.Mode.SRC_OVER);root.addView(im,-1,-1);}
  LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);root.addView(page,-1,-1);
  if(Build.VERSION.SDK_INT>=30)page.setOnApplyWindowInsetsListener((v,i)->{Insets a=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(a.left,a.top,a.right,a.bottom);return i;});
  getWindow().getDecorView().setSystemUiVisibility(night?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
  ScrollView scroll=new ScrollView(this);page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
  LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(dp(16),dp(12),dp(16),dp(16));scroll.addView(body);
  LinearLayout head=row();head.addView(label("CSU  轻提醒",22,ink,true),new LinearLayout.LayoutParams(0,-2,1));TextView more=button("•••",0,this::settings);more.setContentDescription("外观、隐私与关于");head.addView(more,dp(50),dp(50));add(body,head,0);
  Pane hero=panel(1);add(body,hero,18);
  add(hero,label(day.format(DateTimeFormatter.ofPattern("M月d日  EEEE",Locale.CHINA)),14,sub,false),0);
  add(hero,label(done?"今日已标记":"今日待确认",30,ink,true),14);
  add(hero,label(done?"本地标记于  "+prefs.getString(day.toString(),""):"在学校页面完成后，回来标记。",15,sub,false),6);
  add(hero,button(done?"撤销今日标记":"标记为已完成",0,this::toggle),24);
  Pane week=panel(0);add(body,week,14);add(week,label("近七天",17,ink,true),0);LinearLayout days=row();add(week,days,16);
  for(int i=6;i>=0;i--){LocalDate d=day.minusDays(i);boolean yes=prefs.contains(d.toString());TextView item=label((i==0?"今":""+d.getDayOfMonth())+"\n"+(yes?"●":"·"),15,i==0||yes?accent:sub,true);item.setGravity(Gravity.CENTER);item.setContentDescription(d+(yes?" 已标记":" 未标记"));days.addView(item,new LinearLayout.LayoutParams(0,-2,1));}
  add(week,label("仅保存在此设备，以学校记录为准。",13,sub,false),14);
  Pane alarm=panel(0);add(body,alarm,14);add(alarm,label("每日提醒",17,ink,true),0);add(alarm,label("在系统时钟里确认时间、铃声和重复日期。",14,sub,false),8);add(alarm,button("查看系统闹钟",0,()->launch(new Intent(AlarmClock.ACTION_SHOW_ALARMS))),14);
  Pane dock=panel(2);dock.setOrientation(LinearLayout.HORIZONTAL);dock.setGravity(Gravity.CENTER_VERTICAL);LinearLayout.LayoutParams box=new LinearLayout.LayoutParams(-1,-2);box.setMargins(dp(14),dp(4),dp(14),dp(12));page.addView(dock,box);
  dock.addView(button("打开学校门户",1,()->launch(new Intent(Intent.ACTION_VIEW,Uri.parse("https://zhxg.csu.edu.cn/")))),new LinearLayout.LayoutParams(0,-2,1.3f));
  LinearLayout.LayoutParams other=new LinearLayout.LayoutParams(0,-2,1);other.leftMargin=dp(8);dock.addView(button("设置提醒",0,this::alarm),other);setContentView(root);
 }
 void toggle(){LocalDate now=LocalDate.now(Z);if(!now.equals(day)){render();return;}SharedPreferences.Editor e=prefs.edit();String k=now.toString();if(prefs.contains(k))e.remove(k);else e.putString(k,LocalTime.now(Z).format(DateTimeFormatter.ofPattern("HH:mm")));e.apply();render();}
 void launch(Intent i){try{startActivity(i);}catch(ActivityNotFoundException|SecurityException x){toast("没有可用的应用，请检查浏览器或时钟设置");}}
 void alarm(){new TimePickerDialog(this,(v,h,m)->launch(new Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR,h).putExtra(AlarmClock.EXTRA_MINUTES,m).putExtra(AlarmClock.EXTRA_MESSAGE,"校园提醒").putExtra(AlarmClock.EXTRA_SKIP_UI,false).putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS,new ArrayList<>(Arrays.asList(1,2,3,4,5,6,7)))),20,0,true).show();}
 AlertDialog.Builder dialog(){return new AlertDialog.Builder(this,night?android.R.style.Theme_Material_Dialog_Alert:android.R.style.Theme_Material_Light_Dialog_Alert);}
 void settings(){dialog().setTitle("CSU 轻提醒 · 预览版").setItems(new String[]{"选择本地壁纸","恢复渐变","外观模式","隐私与开源说明","清空本地数据"},(d,n)->{
  switch(n){case 0:try{startActivityForResult(Photo.pick(),7);}catch(ActivityNotFoundException x){toast("无法打开图片选择器");}break;
   case 1:clear(false);break;
   case 2:dialog().setSingleChoiceItems(new String[]{"跟随系统","浅色","深色"},prefs.getInt("mode",0),(a,i)->{prefs.edit().putInt("mode",i).apply();a.dismiss();render();}).show();break;
   case 3:dialog().setTitle("隐私与开源说明").setMessage("1.16.0 Preview 1 · 非学校官方应用\n\n本机保存手动标记、外观和壁纸缩略图，直至清空或卸载。日期按北京时间计算。\n\n应用不读取账号、位置或浏览记录。学校页面由外部浏览器处理，闹钟交由系统时钟管理，按设备时区响铃。\n\n本预览版使用 Android 平台 API 与自绘界面，未打包第三方运行库。测试使用 JUnit 4 与 Robolectric。视觉参考 xiaofangstudio/liquid-glass-web。").setPositiveButton("知道了",null).show();break;
   case 4:dialog().setMessage("删除本地标记、壁纸和偏好？已设置的系统闹钟请在时钟中删除。").setNegativeButton("取消",null).setPositiveButton("清空",(a,i)->clear(true)).show();break;}
 }).show();}
 void clear(boolean all){if(all)prefs.edit().clear().apply();photo=null;render();IO.execute(()->Photo.clear(getApplicationContext()));}
 void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_LONG).show();}
 void showPhoto(Bitmap bitmap){runOnUiThread(()->{if(!isDestroyed()&&!isFinishing()){photo=bitmap;render();}});}
 protected void onActivityResult(int code,int result,Intent data){super.onActivityResult(code,result,data);if(code==7&&result==RESULT_OK&&data!=null&&data.getData()!=null)IO.execute(()->{try{showPhoto(Photo.save(getApplicationContext(),data.getData()));}catch(Exception x){runOnUiThread(()->toast("图片无法读取，请换一张"));}});}
}
