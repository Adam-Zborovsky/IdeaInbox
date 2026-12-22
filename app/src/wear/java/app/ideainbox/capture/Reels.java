package app.ideainbox.capture;
import android.app.Activity;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;
public class Reels extends Activity {
 public void onCreate(Bundle state){super.onCreate(state);
  try {startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://www.instagram.com/reels/")).addCategory(Intent.CATEGORY_BROWSABLE));}
  catch(ActivityNotFoundException ex){Toast.makeText(this,"Install Samsung Internet first",Toast.LENGTH_LONG).show();}
  finish();
 }
}
