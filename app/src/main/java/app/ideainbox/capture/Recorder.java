package app.ideainbox.capture;
import android.app.*;
import android.content.*;
import android.media.*;
import android.os.*;
import java.io.*;
import java.util.UUID;

public class Recorder extends Service {
 static volatile boolean active;
 static volatile String status="Ready";
 static long started;
 private MediaRecorder recorder;
 private File draft;
 public IBinder onBind(Intent i){return null;}
 static void buzz(Context c,int ms){c.getSystemService(Vibrator.class).vibrate(VibrationEffect.createOneShot(ms,VibrationEffect.DEFAULT_AMPLITUDE));}
 static NotificationChannel channel(){
  NotificationChannel ch=new NotificationChannel("record","Recording",NotificationManager.IMPORTANCE_LOW);
  ch.setSound(null,null); ch.enableVibration(false); return ch;
 }
 public int onStartCommand(Intent intent,int flags,int id){
  if(intent==null){stopSelf();return START_NOT_STICKY;}
  String action=intent.getAction();
  if(!"record".equals(action)){
   if(active)finish("discard".equals(action));else stopSelf();
   return START_NOT_STICKY;
  }
  if(active)return START_NOT_STICKY;
  try{
   getSystemService(NotificationManager.class).createNotificationChannel(channel());
   PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,Recorder.class).setAction("save"),PendingIntent.FLAG_IMMUTABLE);
   PendingIntent open=PendingIntent.getActivity(this,2,new Intent(this,Capture.class).setAction("show"),PendingIntent.FLAG_IMMUTABLE);
   startForeground(7,new Notification.Builder(this,"record").setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("Recording idea").setContentIntent(open).setOngoing(true).addAction(new Notification.Action.Builder(null,"Stop and save",stop).build()).build());
   draft=new File(getFilesDir(),System.currentTimeMillis()+"_"+UUID.randomUUID()+".part");
   recorder=Build.VERSION.SDK_INT>=31?new MediaRecorder(this):new MediaRecorder();
   recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
   recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
   recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
   recorder.setAudioSamplingRate(44100); recorder.setAudioEncodingBitRate(64000);
   recorder.setOutputFile(draft); recorder.setMaxDuration(300000);
   recorder.setOnInfoListener((r,what,extra)->{if(what==MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED && active)finish(false);});
   recorder.setOnErrorListener((r,what,extra)->{if(active)finish(false);});
   recorder.prepare();recorder.start(); started=SystemClock.elapsedRealtime();active=true;status="Recording";buzz(this,45);
  }catch(Exception ex){release();status="Mic unavailable · retry";stopSelf();}
  return START_NOT_STICKY;
 }
 void release(){if(recorder!=null){recorder.release();recorder=null;}active=false;}
 void finish(boolean discard){
  boolean stopped=false;
  try{recorder.stop();stopped=true;}catch(RuntimeException bad){status="Interrupted · check draft";}finally{release();}
  if(discard)status=draft.delete()?"Discarded":"Draft retained";
  else if(stopped){
   File done=new File(getFilesDir(),draft.getName().replace(".part",".m4a"));
   if(draft.length()>0 && draft.renameTo(done)){status="Saved here";buzz(this,100);Delivery.schedule(this);}else status="Save failed · check draft";
  }
  stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
 }
 public void onDestroy(){if(active)finish(false);super.onDestroy();}
}
