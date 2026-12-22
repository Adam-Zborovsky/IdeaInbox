package app.ideainbox.capture;
import android.app.*;
import android.content.*;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import android.content.pm.PackageManager;
import android.Manifest;
public class Capture extends Activity {
 LinearLayout col;TextView label,detail;Button main,extra;
 final Handler handler=new Handler(Looper.getMainLooper());
 boolean configuring=false;
 int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
 TextView text(int size){TextView t=new TextView(this);t.setTextSize(size);t.setGravity(Gravity.CENTER);t.setTextColor(0xffd7eee9);col.addView(t);return t;}
 Button button(String label,View.OnClickListener action){Button b=new Button(this);b.setText(label);b.setAllCaps(false);b.setMinHeight(dp(48));b.setOnClickListener(action);col.addView(b,-1,-2);return b;}
 void surface(){ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);col=new LinearLayout(this);col.setOrientation(LinearLayout.VERTICAL);col.setGravity(Gravity.CENTER);boolean round=getResources().getConfiguration().isScreenRound();int x=dp(round?24:30);col.setPadding(x,dp(round?18:48),x,dp(round?26:48));scroll.addView(col);setContentView(scroll);}
 void render(){
  configuring=false;surface();label=text(17);
  main=button("Record",v->{if(Recorder.active)stop("save");else record();});main.setTextSize(18);main.setBackgroundColor(0xff98e6ce);main.setTextColor(0xff04241c);
  detail=text(13);extra=button("Setup",v->{if(Recorder.active)new AlertDialog.Builder(this).setMessage("Discard recording?").setPositiveButton("Discard",(d,i)->stop("discard")).setNegativeButton("Keep",null).show();else setup();});
  update();
 }
 void update(){
  if(configuring)return;
  boolean live=Recorder.active;
  label.setText(live?"Recording · "+((SystemClock.elapsedRealtime()-Recorder.started)/1000)+"s":Recorder.status);
  main.setText(live?"Stop & save":"Record");extra.setText(live?"Discard":"Setup");
  int count=Delivery.queue(this).length;
  detail.setText(live?"5 min limit":count+" queued · "+((Vault.prefs(this).contains("data")||Vault.prefs(this).getBoolean("relay",false))?Delivery.message:"Local only"));
 }
 Runnable tick=new Runnable(){public void run(){update();handler.postDelayed(this,700);}};
 public void onCreate(Bundle saved){super.onCreate(saved);render();Delivery.schedule(this);
  if(saved==null&&!Recorder.active&&Intent.ACTION_MAIN.equals(getIntent().getAction()))record();}
 public void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);
  if(Intent.ACTION_MAIN.equals(intent.getAction())&&!Recorder.active){render();record();}}
 public void onResume(){super.onResume();tick.run();}
 public void onPause(){handler.removeCallbacks(tick);super.onPause();}
 void record(){if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},1);return;}
  Recorder.status="Starting…";startForegroundService(new Intent(this,Recorder.class).setAction("record"));}
 public void onRequestPermissionsResult(int n,String[] permissions,int[] results){super.onRequestPermissionsResult(n,permissions,results);if(n==1&&results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED)record();else Recorder.status="Allow microphone";}
 void stop(String action){startService(new Intent(this,Recorder.class).setAction(action));}
 void setup(){configuring=true;surface();text(16).setText("Upload queued notes");
  Setup.add(this);
  button("Back",v->render());
 }
}
