package app.ideainbox.capture;
import android.content.*;
public class Boot extends BroadcastReceiver {
 public void onReceive(Context c,Intent i){Delivery.schedule(c);}
}
