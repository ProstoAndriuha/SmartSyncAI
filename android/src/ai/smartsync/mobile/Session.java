package ai.smartsync.mobile;

import android.content.*;
import android.security.keystore.*;
import android.util.Base64;
import java.security.KeyStore;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

final class Session {
 static String get(Context c)throws Exception {String value=c.getSharedPreferences("account",0).getString("session",null);if(value==null)return null;
  String[] parts=value.split(":",2);Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(parts[0],0)));
  return Api.text(cipher.doFinal(Base64.decode(parts[1],0)));}
 static void save(Context c,String token)throws Exception {Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key());
  String value=Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP)+":"+Base64.encodeToString(cipher.doFinal(token.getBytes("UTF-8")),Base64.NO_WRAP);
  c.getSharedPreferences("account",0).edit().putString("session",value).commit();}
 static javax.crypto.SecretKey key()throws Exception {KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
  if(store.containsAlias("smartsync-session"))return (javax.crypto.SecretKey)store.getKey("smartsync-session",null);
  KeyGenerator generator=KeyGenerator.getInstance("AES","AndroidKeyStore");generator.init(new KeyGenParameterSpec.Builder("smartsync-session",KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes("GCM").setEncryptionPaddings("NoPadding").build());return generator.generateKey();}
 static void clear(Context c){c.getSharedPreferences("account",0).edit().remove("session").commit();}
}
