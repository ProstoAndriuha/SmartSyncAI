package ai.smartsync.mobile;

import org.json.*;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

final class Api {
 static final String ENDPOINT=Endpoint.URL;
 final String token;
 Api(String token){this.token=token;}
 static final class Failure extends IOException {final int code;Failure(int c,String m){super(m);code=c;}}
 static JSONObject json(Object... kv)throws JSONException {JSONObject j=new JSONObject();for(int i=0;i<kv.length;i+=2)j.put((String)kv[i],kv[i+1]==null?JSONObject.NULL:kv[i+1]);return j;}
 byte[] request(String path,String method,byte[] body)throws Exception {
  HttpURLConnection c=(HttpURLConnection)new URL(ENDPOINT+path).openConnection();
  c.setConnectTimeout(10000);c.setReadTimeout(path.endsWith("propose")?100000:20000);c.setInstanceFollowRedirects(false);
  c.setRequestMethod(method);c.setRequestProperty("X-SmartSync-Protocol","2");
  if(token!=null)c.setRequestProperty("Authorization","Bearer "+token);
  c.setRequestProperty("Content-Type",method.equals("PUT")?"application/octet-stream":"application/json");
  try {if(body!=null){c.setDoOutput(true);c.setFixedLengthStreamingMode(body.length);try(OutputStream o=c.getOutputStream()){o.write(body);}}
   int status=c.getResponseCode();InputStream stream=status>=400?c.getErrorStream():c.getInputStream();
   byte[] bytes=read(stream,17*1024*1024);
   if(status<200||status>=300)throw new Failure(status,new String(bytes,StandardCharsets.UTF_8));
   return bytes;
  }finally{c.disconnect();}
 }
 String get(String p)throws Exception{return new String(request(p,"GET",null),StandardCharsets.UTF_8);}
 String post(String p,JSONObject j)throws Exception{return new String(request(p,"POST",j.toString().getBytes(StandardCharsets.UTF_8)),StandardCharsets.UTF_8);}
 static byte[] read(InputStream stream,int max)throws IOException {
  if(stream==null)return new byte[0];try(InputStream s=stream;ByteArrayOutputStream o=new ByteArrayOutputStream()){
   byte[] b=new byte[8192];int n;while((n=s.read(b))!=-1){if(o.size()+n>max)throw new IOException("Fișier prea mare.");o.write(b,0,n);}return o.toByteArray();}
 }
 static String hash(byte[] data)throws Exception {byte[] digest=MessageDigest.getInstance("SHA-256").digest(data);StringBuilder s=new StringBuilder();for(byte b:digest)s.append(String.format(java.util.Locale.ROOT,"%02x",b&255));return s.toString();}
 static String text(byte[] b){return new String(b,StandardCharsets.UTF_8);}
 String member(){return token==null?"":token.split(":",2)[0];}
}
