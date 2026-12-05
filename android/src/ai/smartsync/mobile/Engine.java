package ai.smartsync.mobile;

import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

final class Engine {
 static final ExecutorService IO=Executors.newSingleThreadExecutor();
 static volatile String status="Pregătit";
 static final Object MUTEX=new Object();
 static final Map<String,Long> statusTimes=new HashMap<>();
 static final Map<String,String> statusValues=new HashMap<>();
 static final class Db extends SQLiteOpenHelper {
  final Context context;
  Db(Context c){super(c,"sync.db",null,2);context=c.getApplicationContext();}
  public void onCreate(SQLiteDatabase d){
   d.execSQL("CREATE TABLE history(k TEXT,path TEXT,sha TEXT,at INTEGER,PRIMARY KEY(k,path,sha))");
   d.execSQL("CREATE TABLE binding(account TEXT,project TEXT,uri TEXT,name TEXT,PRIMARY KEY(account,project))");
   d.execSQL("CREATE TABLE baseline(k TEXT,path TEXT,sha TEXT,PRIMARY KEY(k,path))");
   d.execSQL("CREATE TABLE context(k TEXT,path TEXT,base TEXT,received TEXT,PRIMARY KEY(k,path))");
   d.execSQL("CREATE TABLE conflict(k TEXT,path TEXT,base TEXT,local TEXT,remote TEXT,PRIMARY KEY(k,path))");
   d.execSQL("CREATE TABLE journal(k TEXT,path TEXT,old TEXT,next TEXT,temp TEXT,backup TEXT,PRIMARY KEY(k,path))");
  }
  public void onUpgrade(SQLiteDatabase d,int a,int b){if(a<2)d.execSQL("CREATE TABLE history(k TEXT,path TEXT,sha TEXT,at INTEGER,PRIMARY KEY(k,path,sha))");}
  void remember(String k,String p,String sha){if(sha!=null)getWritableDatabase().execSQL("INSERT OR IGNORE INTO history VALUES(?,?,?,?)",new Object[]{k,p,sha,System.currentTimeMillis()});}
  String save(byte[] bytes)throws Exception {String sha=Api.hash(bytes);File folder=new File(context.getFilesDir(),"objects");folder.mkdirs();File file=new File(folder,sha);
   if(!file.exists()){File temp=File.createTempFile("object-",".part",folder);try{try(FileOutputStream s=new FileOutputStream(temp)){s.write(bytes);s.getFD().sync();}if(!temp.renameTo(file))throw new IOException("Istoricul local nu poate fi salvat.");}finally{temp.delete();}}
   return sha;
  }
  byte[] blob(String sha)throws Exception {if(sha==null)return null;try(InputStream s=new FileInputStream(new File(new File(context.getFilesDir(),"objects"),sha))){byte[] bytes=Api.read(s,16*1024*1024);if(!Api.hash(bytes).equals(sha))throw new IOException("Istoric local deteriorat.");return bytes;}}
  List<JSONObject> rows(String table,String where,String...args)throws Exception {List<JSONObject> rows=new ArrayList<>();try(Cursor c=getReadableDatabase().query(table,null,where,args,null,null,null)){while(c.moveToNext()){JSONObject row=new JSONObject();for(int i=0;i<c.getColumnCount();i++)row.put(c.getColumnName(i),c.isNull(i)?JSONObject.NULL:c.getString(i));rows.add(row);}}return rows;}
  void put(String table,Object...kv)throws Exception {ContentValues v=new ContentValues();for(int i=0;i<kv.length;i+=2){if(kv[i+1]==null)v.putNull((String)kv[i]);else v.put((String)kv[i],kv[i+1].toString());}getWritableDatabase().insertWithOnConflict(table,null,v,SQLiteDatabase.CONFLICT_REPLACE);}
  void del(String table,String k,String p){getWritableDatabase().delete(table,"k=? AND path=?",new String[]{k,p});}
  Map<String,String> base(String k)throws Exception {Map<String,String> m=new LinkedHashMap<>();for(JSONObject j:rows("baseline","k=?",k)){String sha=str(j,"sha");if(sha!=null)m.put(j.getString("path"),sha);}return m;}
  void setBase(String k,String p,String sha)throws Exception {if(sha==null)del("baseline",k,p);else put("baseline","k",k,"path",p,"sha",sha);}
  void detach(String account,String project)throws Exception {getWritableDatabase().delete("binding","account=? AND project=?",new String[]{account,project});String k=account+"|"+project;for(String t:new String[]{"baseline","context","conflict","journal"})getWritableDatabase().delete(t,"k=?",new String[]{k});}
 }
 static String str(JSONObject j,String key){return j.isNull(key)?null:j.optString(key,null);}
 static String route(String id,String action){return "/p/"+id+"/"+action;}
 static Map<String,String> map(JSONObject json)throws Exception {Map<String,String> m=new LinkedHashMap<>();Iterator<String> keys=json.keys();while(keys.hasNext()){String k=keys.next();m.put(k,json.getString(k));}return m;}
 static List<JSONObject> projects(Api api)throws Exception {List<JSONObject> out=new ArrayList<>();String body=api.get("/projects");for(String line:body.split("\n")){if(line.isEmpty())continue;String[] f=line.split("\t");out.add(Api.json("id",f[0],"name",Api.text(android.util.Base64.decode(f[1],android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP)),"role",f[2]));}return out;}
 static void attach(Context c,String id,String name,String uri)throws Exception {synchronized(MUTEX){String token=Session.get(c);if(token==null)throw new IOException("Intră în cont.");Api api=new Api(token);try(Db db=new Db(c)){
   String account=api.member();List<JSONObject> old=db.rows("binding","account=? AND project=?",account,id);if(!old.isEmpty()&&!old.get(0).getString("uri").equals(uri))throw new IOException("Deconectează întâi directorul vechi.");
   // One tree must never synchronize with two unrelated projects or accounts.
   for(JSONObject b:db.rows("binding",null))if(b.getString("uri").equals(uri)&&(!b.getString("project").equals(id)||!b.getString("account").equals(account)))throw new IOException("Directorul este deja folosit de alt proiect sau cont.");
   db.put("binding","account",account,"project",id,"name",name,"uri",uri);
  }} }
 static void syncAll(Context c)throws Exception {synchronized(MUTEX){String token=Session.get(c);if(token==null)return;Api api=new Api(token);
  Map<String,String> roles=new HashMap<>();for(JSONObject p:projects(api))roles.put(p.getString("id"),p.getString("role"));
  int conflicts=0;List<String> errors=new ArrayList<>();try(Db db=new Db(c)){
   for(JSONObject binding:db.rows("binding","account=?",api.member())){
    String id=binding.getString("project");if(!roles.containsKey(id)){db.detach(api.member(),id);continue;}if(c.getSharedPreferences("sync",0).getBoolean("paused:"+api.member()+"|"+id,false))continue;
    try {conflicts+=sync(c,db,api,binding,roles.get(id));}catch(Exception e){errors.add(binding.getString("name")+": "+e.getMessage());}
   }
  }status=!errors.isEmpty()?String.join("\n",errors):conflicts>0?conflicts+" conflicte · alege o soluție":"La zi · "+new java.text.SimpleDateFormat("HH:mm:ss",Locale.ROOT).format(new Date());
 }}
 static byte[] fetch(Db db,Api api,String id,String sha)throws Exception {
  try{return db.blob(sha);}catch(FileNotFoundException ignored){}
  byte[] bytes=api.request(route(id,"blob/")+sha,"GET",null);if(!Api.hash(bytes).equals(sha))throw new IOException("Verificarea descărcării a eșuat.");db.save(bytes);return bytes;
 }
 static void context(Db db,String k,String p,String before,String received)throws Exception {
  List<JSONObject> existing=db.rows("context","k=? AND path=?",k,p);
  if(existing.isEmpty()&&before==null)return;
  String original=existing.isEmpty()?before:str(existing.get(0),"base");
  db.put("context","k",k,"path",p,"base",original,"received",received);
 }
 static void recover(Db db,Vault vault,String k)throws Exception {
  for(JSONObject j:db.rows("journal","k=?",k)){
   String p=j.getString("path"),old=str(j,"old"),next=str(j,"next");String actual=vault.hash(p);
   android.net.Uri parent=vault.parent(p,true);Vault.Item backup=vault.child(parent,j.getString("backup"));Vault.Item temp=vault.child(parent,j.getString("temp"));
   if(Objects.equals(actual,next)) {
    context(db,k,p,old,next);db.setBase(k,p,next);db.remember(k,p,old);db.remember(k,p,next);
    if(backup!=null)vault.remove(backup.uri);if(temp!=null)vault.remove(temp.uri);db.del("journal",k,p);
   }else if(actual==null&&backup!=null){vault.rename(backup.uri,p.substring(p.lastIndexOf('/')+1));if(temp!=null)vault.remove(temp.uri);db.del("journal",k,p);}
   else if(Objects.equals(actual,old)){if(temp!=null)vault.remove(temp.uri);if(backup!=null)vault.remove(backup.uri);db.del("journal",k,p);}
   else throw new IOException("O scriere a fost întreruptă în "+p+". Copia de siguranță se păstrează; verifică directorul înainte de reluare.");
  }
 }
 static void apply(Db db,Vault vault,String k,String p,String expected,String next,byte[] bytes)throws Exception {
  if(!Objects.equals(vault.hash(p),expected))throw new IOException("Fișierul se modifică: "+p+". Se va reîncerca.");
  String uid=UUID.randomUUID().toString(),temp=Vault.INTERNAL+uid+".tmp",backup=Vault.INTERNAL+uid+".bak";
  android.net.Uri parent=vault.parent(p,true);Vault.Item original=vault.find(p);
  db.put("journal","k",k,"path",p,"old",expected,"next",next,"temp",temp,"backup",backup);
  android.net.Uri prepared=bytes==null?null:vault.create(parent,temp,bytes);
  if(!Objects.equals(vault.hash(p),expected))throw new IOException("Fișierul a fost schimbat în timpul sincronizării: "+p);
  if(original!=null)vault.rename(original.uri,backup);
  if(prepared!=null)vault.rename(prepared,p.substring(p.lastIndexOf('/')+1));
  recover(db,vault,k);
 }
 static int sync(Context c,Db db,Api api,JSONObject binding,String role)throws Exception {
  String id=binding.getString("project"),k=api.member()+"|"+id;Vault vault=new Vault(c,binding.getString("uri"));recover(db,vault,k);
  Map<String,String> local=vault.scan(db),base=db.base(k);for(Map.Entry<String,String> e:local.entrySet())db.remember(k,e.getKey(),e.getValue());JSONObject state=new JSONObject(api.get(route(id,"state"))),head=state.getJSONObject("manifest");
  Map<String,String> remote=map(head.getJSONObject("files"));long revision=head.getLong("revision");
  Map<String,String> locked=new HashMap<>();JSONArray locks=state.getJSONArray("locks");for(int i=0;i<locks.length();i++){JSONObject l=locks.getJSONObject(i);if(!l.getString("owner").equals(api.member())&&l.getLong("expires")>System.currentTimeMillis()/1000)locked.put(l.getString("path"),l.getString("owner"));}
  // An explicitly approved server merge may replace only one of the exact source variants.
  JSONArray approved=state.optJSONArray("approvals");if(approved!=null)for(int i=0;i<approved.length();i++){
   JSONObject a=approved.getJSONObject(i);String p=a.getString("path"),ours=local.get(p),result=a.getString("result");
   if(result.equals(remote.get(p))&&!result.equals(ours)&&(Objects.equals(ours,a.getString("local"))||Objects.equals(ours,a.getString("remote")))){
    apply(db,vault,k,p,ours,result,fetch(db,api,id,result));db.del("context",k,p);db.del("conflict",k,p);local.put(p,result);base.put(p,result);
   }
  }
  Map<String,JSONObject> contexts=new HashMap<>();for(JSONObject x:db.rows("context","k=?",k))contexts.put(x.getString("path"),x);
  Set<String> paths=new TreeSet<>();paths.addAll(base.keySet());paths.addAll(local.keySet());paths.addAll(remote.keySet());
  JSONObject outgoing=new JSONObject();int conflicts=0;boolean editable=!role.equals("reader");
  for(String p:paths){Vault.path(p);String b=base.get(p),l=local.get(p),r=remote.get(p);JSONObject old=contexts.get(p);
   if(Objects.equals(l,r)){db.setBase(k,p,r);db.del("conflict",k,p);continue;}
   String conflictBase=b;
   boolean stale=old!=null&&!Objects.equals(l,str(old,"received"));
   if(stale)conflictBase=str(old,"base");
   if(!stale&&Objects.equals(l,b)){
    if(r!=null)fetch(db,api,id,r);
    apply(db,vault,k,p,l,r,r==null?null:db.blob(r));db.del("conflict",k,p);
   } else if(!stale&&Objects.equals(r,b)){
    if(editable&&!locked.containsKey(p))outgoing.put(p,l==null?JSONObject.NULL:l);
   }else{
    db.put("conflict","k",k,"path",p,"base",conflictBase,"local",l,"remote",r);conflicts++;
   }
  }
  if(outgoing.length()>0){Iterator<String> keys=outgoing.keys();while(keys.hasNext()){String p=keys.next(),sha=str(outgoing,p);if(sha!=null)api.request(route(id,"blob/")+sha,"PUT",db.blob(sha));}
   api.post(route(id,"commit"),Api.json("revision",revision,"files",outgoing));
   keys=outgoing.keys();while(keys.hasNext()){String p=keys.next();db.setBase(k,p,str(outgoing,p));db.del("context",k,p);db.del("conflict",k,p);}
  }
  String diagnostic=conflicts>0?"conflict":!locked.isEmpty()?"blocked":"ready";
  if(!diagnostic.equals(statusValues.get(k))||System.currentTimeMillis()-statusTimes.getOrDefault(k,0L)>20000){api.post(route(id,"status"),Api.json("version","2.0.1","platform","Android","state",diagnostic));statusValues.put(k,diagnostic);statusTimes.put(k,System.currentTimeMillis());}
  return conflicts;
 }
 static void restore(Context c,String id,String path,String sha)throws Exception {synchronized(MUTEX){Api api=new Api(Session.get(c));String k=api.member()+"|"+id;try(Db db=new Db(c)){
  JSONObject binding=db.rows("binding","account=? AND project=?",api.member(),id).get(0);Vault vault=new Vault(c,binding.getString("uri"));
  byte[] current=vault.read(path);String expected=current==null?null:db.save(current);db.remember(k,path,expected);
  JSONObject head=new JSONObject(api.get(route(id,"state"))).getJSONObject("manifest");byte[] bytes=db.blob(sha);api.request(route(id,"blob/")+sha,"PUT",bytes);
  api.post(route(id,"commit"),Api.json("revision",head.getLong("revision"),"files",Api.json(path,sha)));
  apply(db,vault,k,path,expected,sha,bytes);db.del("context",k,path);db.del("conflict",k,path);
 }}}
 static void resolve(Context c,String id,String p,String choice)throws Exception {synchronized(MUTEX){Api api=new Api(Session.get(c));String k=api.member()+"|"+id;try(Db db=new Db(c)){
  JSONObject binding=db.rows("binding","account=? AND project=?",api.member(),id).get(0),conflict=db.rows("conflict","k=? AND path=?",k,p).get(0);
  Vault vault=new Vault(c,binding.getString("uri"));String l=str(conflict,"local"),r=str(conflict,"remote");
  if(!Objects.equals(vault.hash(p),l))throw new IOException("Fișierul local s-a schimbat. Verifică din nou.");
  JSONObject head=new JSONObject(api.get(route(id,"state"))).getJSONObject("manifest");if(!Objects.equals(str(head.getJSONObject("files"),p),r))throw new IOException("Versiunea echipei s-a schimbat. Verifică din nou.");
  if(choice.equals("remote")){apply(db,vault,k,p,l,r,r==null?null:fetch(db,api,id,r));}
  else {if(l!=null)api.request(route(id,"blob/")+l,"PUT",db.blob(l));api.post(route(id,"commit"),Api.json("revision",head.getLong("revision"),"files",Api.json(p,l)));db.setBase(k,p,l);}
  db.del("context",k,p);db.del("conflict",k,p);
 }}}
}
