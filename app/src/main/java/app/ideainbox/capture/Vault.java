package app.ideainbox.capture;
import android.content.*;
import android.security.keystore.*;
import java.security.KeyStore;
import android.util.Base64;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.charset.StandardCharsets;
import java.net.URI;
final class Vault {
 static final String NAME="ideaUpload";
 static SharedPreferences prefs(Context c){return c.getSharedPreferences(NAME,0);}
 static synchronized SecretKey key() throws Exception {
  KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
  if(ks.containsAlias(NAME))return (SecretKey)ks.getKey(NAME,null);
  KeyGenerator gen=KeyGenerator.getInstance("AES","AndroidKeyStore");
  gen.init(new KeyGenParameterSpec.Builder(NAME,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());return gen.generateKey();
 }
 static void save(Context c,String base,String token)throws Exception{
  URI u=URI.create(base);
  if(!"https".equals(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||!token.matches("[!-~]{32,512}"))throw new IllegalArgumentException();
  Cipher box=Cipher.getInstance("AES/GCM/NoPadding");box.init(Cipher.ENCRYPT_MODE,key());
  byte[] data=box.doFinal((base.replaceFirst("/+$","")+"\n"+token).getBytes(StandardCharsets.UTF_8));
  if(!prefs(c).edit().putString("iv",Base64.encodeToString(box.getIV(),2)).putString("data",Base64.encodeToString(data,2)).commit())throw new IllegalStateException();
 }
 static String[] read(Context c)throws Exception{
  SharedPreferences p=prefs(c);Cipher box=Cipher.getInstance("AES/GCM/NoPadding");
  box.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(p.getString("iv",""),2)));
  return new String(box.doFinal(Base64.decode(p.getString("data",""),2)),StandardCharsets.UTF_8).split("\n",2);
 }
}
