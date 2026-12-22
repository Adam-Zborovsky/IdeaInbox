package app.ideainbox.capture;
import android.view.View;
import android.text.InputType;
import android.widget.*;
class Setup {
 static void add(Capture c){
  EditText url=new EditText(c);url.setHint("HTTPS base URL");url.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);c.col.addView(url,-1,-2);
  EditText token=new EditText(c);token.setSaveEnabled(false);token.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);token.setHint("Upload token");token.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);c.col.addView(token,-1,-2);
  c.button("Save & sync",v->{try{Vault.save(c,url.getText().toString().trim(),token.getText().toString().trim());token.setText("");Delivery.schedule(c);c.render();}catch(Exception ex){Toast.makeText(c,"Check URL and token",Toast.LENGTH_LONG).show();}});
 }
}
