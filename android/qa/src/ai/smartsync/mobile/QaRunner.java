package ai.smartsync.mobile;
import android.app.*;import android.content.*;import android.os.*;import org.json.*;import java.util.*;
public final class QaRunner extends Instrumentation {
 Bundle args;
 @Override public void onCreate(Bundle b){args=b;start();}
 void check(boolean condition,String name){if(!condition)throw new AssertionError(name);android.util.Log.i("SmartSyncQA","PASS "+name);}
 @Override public void onStart(){Bundle result=new Bundle();try{Context c=getTargetContext();String phase=args.getString("phase","sync");
  if(phase.equals("identity")){result.putString("identity",Api.json("user",c.getSharedPreferences("qa",0).getString("user",""),"pass",c.getSharedPreferences("qa",0).getString("pass",""),"id",c.getSharedPreferences("qa",0).getString("id","")).toString());}
  else if(phase.equals("setup")){JSONObject reuse=args.containsKey("reuse")?new JSONObject(Api.text(android.util.Base64.decode(args.getString("reuse"),android.util.Base64.NO_WRAP))):null;String user=reuse==null?"qaandroid"+System.currentTimeMillis():reuse.getString("user");String pass=reuse==null?"QaMobile1205-Test":reuse.getString("pass");Api publicApi=new Api(null);String token=publicApi.post(reuse==null?"/auth/register":"/auth/login",Api.json("username",user,"password",pass));Session.save(c,token);Api a=new Api(token);String id=reuse==null?a.post("/projects/create",Api.json("name","Obsidian Android QA")):reuse.getString("id");c.getSharedPreferences("qa",0).edit().putString("user",user).putString("pass",pass).putString("id",id).commit();result.putString("project",id);
   c.startActivity(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TASK));
  }else {synchronized(Engine.MUTEX){c.stopService(new Intent(c,SyncService.class));String id=c.getSharedPreferences("qa",0).getString("id",null);Api a=new Api(Session.get(c));String k=a.member()+"|"+id;
   try(Engine.Db db=new Engine.Db(c)){List<JSONObject> bindings=db.rows("binding","account=? AND project=?",a.member(),id);check(bindings.size()==1,"folder selected persistently");Vault vault=new Vault(c,bindings.get(0).getString("uri"));
    if(phase.startsWith("device")){Engine.syncAll(c);check(Engine.status.startsWith("La zi"),"device synchronizes "+phase);
    if(phase.equals("deviceB")){check(vault.find("paused.md")!=null,"second phone downloads existing notes");vault.create(vault.root,"phone2.md","from-phone-2".getBytes("UTF-8"));Vault.Item note=vault.find("paused.md");try(java.io.OutputStream out=c.getContentResolver().openOutputStream(note.uri,"rwt")){out.write("edited-on-phone-2".getBytes("UTF-8"));}Engine.syncAll(c);check(db.rows("conflict","k=?",k).isEmpty(),"editing initially downloaded note needs no false conflict");}
    else if(phase.equals("deviceA")){check(vault.find("phone2.md")!=null,"first phone receives second phone note");check(Api.text(vault.read("paused.md")).equals("edited-on-phone-2"),"second phone edit reaches first phone");vault.create(vault.root,"phone1.md","from-phone-1".getBytes("UTF-8"));Engine.syncAll(c);}
    else {check(vault.find("phone1.md")!=null,"second phone receives first phone note");check(db.rows("history","k=? AND path=?",k,"paused.md").size()>=2,"named note history retained");}
    }else {
    String path="notițe/zi.md";android.net.Uri parent=vault.parent(path,true);Vault.Item existing=vault.find(path);if(existing==null)vault.create(parent,"zi.md","# Original\n".getBytes("UTF-8"));Engine.syncAll(c);check(Engine.status.startsWith("La zi"),"phone uploads note");
    String second= new Api(null).post("/auth/login",Api.json("username",c.getSharedPreferences("qa",0).getString("user",""),"password",c.getSharedPreferences("qa",0).getString("pass","")));Api other=new Api(second);check(!second.equals(a.token),"independent session same account");
    JSONObject head=new JSONObject(other.get(Engine.route(id,"state"))).getJSONObject("manifest");String before=head.getJSONObject("files").getString(path);byte[] newer="# From second device\n".getBytes("UTF-8");String sha=Api.hash(newer);other.request(Engine.route(id,"blob/")+sha,"PUT",newer);other.post(Engine.route(id,"commit"),Api.json("revision",head.getLong("revision"),"files",Api.json(path,sha)));
    Engine.syncAll(c);check(sha.equals(vault.hash(path)),"same account remote change downloads");
    // Save an external editor's old buffer after the remote version was received.
    Vault.Item note=vault.find(path);try(java.io.OutputStream out=c.getContentResolver().openOutputStream(note.uri,"rwt")){out.write("# Local offline change\n".getBytes("UTF-8"));}
    Engine.syncAll(c);check(db.rows("conflict","k=? AND path=?",k,path).size()==1,"stale editor buffer becomes conflict");check(!sha.equals(vault.hash(path)),"local variant preserved during conflict");
    Engine.resolve(c,id,path,"remote");Engine.syncAll(c);check(sha.equals(vault.hash(path)),"explicit remote choice resolves conflict");
    // Remote deletion is kept in private content-addressed history.
    head=new JSONObject(other.get(Engine.route(id,"state"))).getJSONObject("manifest");other.post(Engine.route(id,"commit"),Api.json("revision",head.getLong("revision"),"files",Api.json(path,null)));Engine.syncAll(c);check(vault.find(path)==null,"remote deletion applied");check(Api.hash(db.blob(sha)).equals(sha),"deleted bytes retained in history");
    byte[] attachment=new byte[]{0,1,2,-1,42};vault.create(vault.parent("atașamente/test.bin",true),"test.bin",attachment);Engine.syncAll(c);head=new JSONObject(a.get(Engine.route(id,"state"))).getJSONObject("manifest");check(head.getJSONObject("files").getString("atașamente/test.bin").equals(Api.hash(attachment)),"nested unicode binary attachment");
    c.getSharedPreferences("sync",0).edit().putBoolean("paused:"+k,true).commit();vault.create(vault.root,"paused.md","paused".getBytes("UTF-8"));Engine.syncAll(c);head=new JSONObject(a.get(Engine.route(id,"state"))).getJSONObject("manifest");check(!head.getJSONObject("files").has("paused.md"),"pause suppresses upload");c.getSharedPreferences("sync",0).edit().putBoolean("paused:"+k,false).commit();Engine.syncAll(c);head=new JSONObject(a.get(Engine.route(id,"state"))).getJSONObject("manifest");check(head.getJSONObject("files").has("paused.md"),"resume needs no folder picker");
    String journalPath="recovery.md";byte[] original="recovery-original".getBytes("UTF-8");vault.create(vault.root,journalPath,original);String old=db.save(original);String backup=Vault.INTERNAL+"qa.bak",temp=Vault.INTERNAL+"qa.tmp";db.put("journal","k",k,"path",journalPath,"old",old,"next",Api.hash("new".getBytes("UTF-8")),"backup",backup,"temp",temp);vault.rename(vault.find(journalPath).uri,backup);Engine.recover(db,vault,k);check(old.equals(vault.hash(journalPath)),"interrupted replacement restores original");
    Engine.syncAll(c);check(new Engine.Db(c).rows("binding","account=? AND project=?",a.member(),id).size()==1,"binding survives reopened database");
    }
   }
  }}result.putString("stream","PASS Android "+phase+"\n");finish(Activity.RESULT_OK,result);
 }catch(Throwable e){result.putString("stream",android.util.Log.getStackTraceString(e));finish(Activity.RESULT_CANCELED,result);}}
}
