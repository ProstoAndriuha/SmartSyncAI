package ai.smartsync.mobile;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;

public final class MainActivity extends Activity {
 LinearLayout body;TextView subtitle;JSONObject project;String pendingId,pendingName;boolean busy;String invitation="";
 final Handler handler=new Handler(Looper.getMainLooper());
 interface Task {void run()throws Exception;}
 interface Result<T>{T run()throws Exception;}
 interface Success<T>{void done(T value)throws Exception;}
 final Runnable ticker=new Runnable(){public void run(){if(subtitle!=null)subtitle.setText(Engine.status);handler.postDelayed(this,1500);}};
 @Override public void onCreate(Bundle saved){super.onCreate(saved);getWindow().getDecorView().setOnApplyWindowInsetsListener((v,i)->{v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());return i;});
  if(saved!=null){pendingId=saved.getString("pendingId");pendingName=saved.getString("pendingName");}
  Uri data=getIntent().getData();if(data!=null&&"invite".equals(data.getHost()))invitation=data.getLastPathSegment();
  try{if(Session.get(this)==null)login();else {home();startFast();}}catch(Exception e){Session.clear(this);login();error(e);}
  handler.post(ticker);
 }
 @Override protected void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b);b.putString("pendingId",pendingId);b.putString("pendingName",pendingName);}
 @Override protected void onDestroy(){handler.removeCallbacks(ticker);super.onDestroy();}
 int dp(int v){return Math.round(v*getResources().getDisplayMetrics().density);}
 void screen(String title,String description){
  LinearLayout outer=new LinearLayout(this);outer.setOrientation(1);outer.setBackgroundColor(Color.rgb(247,245,252));
  LinearLayout top=new LinearLayout(this);top.setPadding(dp(16),dp(8),dp(16),dp(8));top.setGravity(Gravity.CENTER_VERTICAL);
  TextView brand=new TextView(this);brand.setText("SmartSync AI");brand.setTextColor(Color.rgb(75,51,139));brand.setTextSize(21);brand.setTypeface(null,1);top.addView(brand,new LinearLayout.LayoutParams(0,dp(48),1));
  Button menu=new Button(this);menu.setText("☰");menu.setContentDescription("Meniu");menu.setOnClickListener(v->new AlertDialog.Builder(this).setItems(new String[]{"Proiecte","Setări","Ieși din cont"},(d,n)->{if(n==0)home();if(n==1)settings();if(n==2)confirm("Ieși din cont?","Directoarele și fișierele locale se păstrează.",()->{try{Api a=api();Engine.IO.submit(()->{try{a.post("/auth/logout",Api.json());}catch(Exception ignored){}});}catch(Exception ignored){}stopService(new Intent(this,SyncService.class));getSystemService(android.app.job.JobScheduler.class).cancel(100);Session.clear(this);project=null;login();});}).show());top.addView(menu);outer.addView(top);
  ScrollView scroll=new ScrollView(this);body=new LinearLayout(this);body.setOrientation(1);body.setPadding(dp(20),dp(12),dp(20),dp(24));scroll.addView(body);outer.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(outer);
  TextView h=text(title,26);h.setTypeface(null,1);body.addView(h);if(description!=null&&!description.isEmpty())body.addView(text(description,15));subtitle=text(Engine.status,13);subtitle.setTextColor(Color.rgb(96,83,126));body.addView(subtitle);}
 TextView text(String value,int size){TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(Color.rgb(39,34,53));t.setPadding(0,dp(7),0,dp(7));return t;}
 LinearLayout card(String title,String detail){LinearLayout card=new LinearLayout(this);card.setOrientation(1);card.setPadding(dp(16),dp(12),dp(16),dp(12));android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();bg.setColor(Color.WHITE);bg.setCornerRadius(dp(18));card.setBackground(bg);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(14);body.addView(card,lp);TextView h=text(title,18);h.setTypeface(null,1);card.addView(h);if(detail!=null)card.addView(text(detail,14));return card;}
 Button button(LinearLayout target,String title,Runnable action){Button b=new Button(this);b.setText(title);b.setAllCaps(false);b.setTextColor(Color.rgb(85,56,153));android.graphics.drawable.GradientDrawable background=new android.graphics.drawable.GradientDrawable();background.setColor(Color.rgb(237,231,250));background.setCornerRadius(dp(12));b.setBackground(background);b.setElevation(0);b.setOnClickListener(v->{if(!busy)action.run();});LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,dp(48));params.topMargin=dp(8);target.addView(b,params);return b;}
 EditText field(LinearLayout target,String hint,boolean password){EditText e=new EditText(this);e.setSingleLine(true);e.setHint(hint);if(password)e.setInputType(129);target.addView(e,new LinearLayout.LayoutParams(-1,dp(56)));return e;}
 <T>void async(Result<T> task,Success<T> done){if(busy)return;busy=true;ProgressDialog progress=new ProgressDialog(this);progress.setMessage("Se pregătește…");progress.setCancelable(false);progress.show();Engine.IO.submit(()->{try{T result=task.run();runOnUiThread(()->{busy=false;if(!isFinishing())progress.dismiss();try{if(!isDestroyed())done.done(result);}catch(Exception e){error(e);}});}catch(Exception e){runOnUiThread(()->{busy=false;if(!isFinishing())progress.dismiss();if(!isDestroyed())error(e);});}});}
 void error(Exception e){new AlertDialog.Builder(this).setTitle("Nu s-a finalizat").setMessage(e.getMessage()==null?"Verifică conexiunea și încearcă din nou.":e.getMessage()).setPositiveButton("Închide",null).show();}
 void confirm(String title,String message,Task action){new AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Anulează",null).setPositiveButton("Confirmă",(d,n)->{try{action.run();}catch(Exception e){error(e);}}).show();}
 Api api()throws Exception {String token=Session.get(this);if(token==null)throw new java.io.IOException("Intră în cont.");return new Api(token);}
 void login() {
  subtitle = null;
  ScrollView scroll = new ScrollView(this);
  scroll.setFillViewport(true);
  scroll.setBackgroundColor(Color.rgb(247, 245, 252));

  LinearLayout page = new LinearLayout(this);
  page.setOrientation(LinearLayout.VERTICAL);
  page.setGravity(Gravity.CENTER);
  page.setPadding(dp(24), dp(28), dp(24), dp(28));
  scroll.addView(page);

  ImageView logo = new ImageView(this);
  logo.setImageResource(R.drawable.icon);
  page.addView(logo, new LinearLayout.LayoutParams(dp(58), dp(58)));

  TextView brand = text("SmartSync AI", 27);
  brand.setTypeface(null, android.graphics.Typeface.BOLD);
  brand.setGravity(Gravity.CENTER);
  brand.setPadding(0, dp(12), 0, dp(26));
  page.addView(brand);

  LinearLayout form = new LinearLayout(this);
  form.setOrientation(LinearLayout.VERTICAL);
  int width = Math.max(0, Math.min(400, getResources().getConfiguration().screenWidthDp - 48));
  page.addView(form, new LinearLayout.LayoutParams(dp(width), -2));

  EditText user = loginField(form, "Nume de utilizator", android.text.InputType.TYPE_CLASS_TEXT);
  user.setAutofillHints(View.AUTOFILL_HINT_USERNAME);
  EditText pass = loginField(form, "Parolă", android.text.InputType.TYPE_CLASS_TEXT
      | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
  pass.setAutofillHints(View.AUTOFILL_HINT_PASSWORD);
  EditText otp = loginField(form, "Cod de autentificare", android.text.InputType.TYPE_CLASS_TEXT);
  otp.setVisibility(View.GONE);

  boolean[] registering = {false};
  Button submit = button(form, "Conectează-te", () -> authenticate(user, pass, otp, registering[0]));
  submit.setTextColor(Color.WHITE);
  submit.setBackground(loginShape(Color.rgb(91, 64, 167)));
  Button switchMode = button(form, "Creează un cont", () -> {});
  switchMode.setBackgroundColor(Color.TRANSPARENT);
  switchMode.setOnClickListener(v -> {
   if (busy) return;
   registering[0] = !registering[0];
   submit.setText(registering[0] ? "Creează un cont" : "Conectează-te");
   switchMode.setText(registering[0] ? "Înapoi la conectare" : "Creează un cont");
   pass.setAutofillHints(registering[0] ? "newPassword" : View.AUTOFILL_HINT_PASSWORD);
   otp.setText("");
   otp.setVisibility(View.GONE);
  });
  pass.setOnEditorActionListener((v, action, event) -> {
   if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
   submit.performClick();
   return true;
  });
  otp.setOnEditorActionListener((v, action, event) -> {
   if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
   submit.performClick();
   return true;
  });

  page.setFocusableInTouchMode(true);
  setContentView(scroll);
  page.requestFocus();
 }

 private android.graphics.drawable.GradientDrawable loginShape(int color) {
  android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
  shape.setColor(color);
  shape.setCornerRadius(dp(14));
  return shape;
 }

 private EditText loginField(LinearLayout form, String hint, int inputType) {
  EditText field = new EditText(this);
  field.setSingleLine(true);
  field.setInputType(inputType);
  field.setHint(hint);
  field.setTextSize(16);
  field.setPadding(dp(16), dp(12), dp(16), dp(12));
  android.graphics.drawable.GradientDrawable background = loginShape(Color.WHITE);
  background.setStroke(dp(1), Color.rgb(220, 214, 235));
  field.setBackground(background);
  field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
  LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
  params.bottomMargin = dp(10);
  field.setMinHeight(dp(52));
  form.addView(field, params);
  return field;
 }

 void authenticate(EditText user, EditText pass, EditText otp, boolean register) {
  String username = user.getText().toString().trim();
  String password = pass.getText().toString();
  String code = otp.getText().toString().trim();
  if (username.isEmpty()) {
   user.setError("Introdu numele de utilizator.");
   user.requestFocus();
   return;
  }
  if (password.isEmpty() || (register && password.length() < 8)) {
   pass.setError(register ? "Folosește cel puțin 8 caractere." : "Introdu parola.");
   pass.requestFocus();
   return;
  }
  async(() -> {
   try {
    String token = new Api(null).post(register ? "/auth/register" : "/auth/login",
        Api.json("username", username, "password", password, "otp", code));
    Session.save(this, token);
    return true;
   } catch (Api.Failure failure) {
    if (!register && failure.code == 428) return false;
    throw failure;
   }
  }, signedIn -> {
   if (!signedIn) {
    otp.setVisibility(View.VISIBLE);
    otp.requestFocus();
    getSystemService(android.view.inputmethod.InputMethodManager.class)
        .showSoftInput(otp, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
    return;
   }
   SyncJob.schedule(this);
   home();
  });
 }
 void home(){project=null;screen("Proiecte",null);
  button(body,"Proiect nou",()->input("Proiect nou","Nume",value->async(()->api().post("/projects/create",Api.json("name",value)),id->home())));
  button(body,"Folosește o invitație",()->input("Invitație","Link sau cod",value->{String code=value.trim();if(code.contains("/"))code=code.substring(code.lastIndexOf('/')+1);final String v=code;async(()->api().post("/projects/join",Api.json("code",v)),id->home());}));
  async(()->{Api a=api();List<JSONObject> p=Engine.projects(a);String inbox=a.get("/invitations");return new Object[]{p,inbox};},result->{
   @SuppressWarnings("unchecked") List<JSONObject> list=(List<JSONObject>)result[0];
   for(String line:((String)result[1]).split("\n")){if(line.isEmpty())continue;String[] f=line.split("\t");String name=Api.text(android.util.Base64.decode(f[1],android.util.Base64.URL_SAFE));LinearLayout c=card("Invitație · "+name,"De la "+f[2]);button(c,"Acceptă",()->async(()->api().post("/invitations/accept",Api.json("id",f[0])),id->home()));button(c,"Refuză",()->async(()->api().post("/invitations/decline",Api.json("id",f[0])),id->home()));}
   for(JSONObject p:list){LinearLayout c=card(p.getString("name"),p.getString("role"));button(c,"Deschide",()->{project=p;details();});}
   if(!invitation.isEmpty()){String code=invitation;invitation="";confirm("Intră în proiect?","Vei accepta invitația primită.",()->async(()->api().post("/projects/join",Api.json("code",code)),id->home()));}
  });}
 interface Input {void done(String value)throws Exception;}
 void input(String title,String hint,Input action){EditText e=new EditText(this);e.setSingleLine(true);e.setHint(hint);new AlertDialog.Builder(this).setTitle(title).setView(e).setNegativeButton("Anulează",null).setPositiveButton("Continuă",(d,n)->{try{action.done(e.getText().toString());}catch(Exception ex){error(ex);}}).show();}
 String id(){return project.optString("id");}
 String key()throws Exception{return api().member()+"|"+id();}
 String uri()throws Exception {try(Engine.Db db=new Engine.Db(this)){List<JSONObject> rows=db.rows("binding","account=? AND project=?",api().member(),id());return rows.isEmpty()?null:rows.get(0).getString("uri");}}
 void details(){if(project==null){home();return;}screen(project.optString("name"),null);
  try{String uri=uri();if(uri==null){LinearLayout c=card("Conectează un director","Pentru Obsidian, alege directorul seifului (vault), cu notițele și atașamentele lui.");button(c,"Alege directorul",()->choose());}
   else {LinearLayout c=card("Director conectat",Uri.decode(Uri.parse(uri).getLastPathSegment()));String k=key();boolean paused=getSharedPreferences("sync",0).getBoolean("paused:"+k,false);
    button(c,paused?"Reia sincronizarea":"Sincronizează acum",()->{getSharedPreferences("sync",0).edit().putBoolean("paused:"+k,false).apply();startFast();async(()->{Engine.syncAll(this);return true;},v->details());});
    button(c,"Oprește sincronizarea",()->confirm("Oprești sincronizarea?","Directorul rămâne asociat și fișierele se păstrează. Poți relua oricând.",()->{getSharedPreferences("sync",0).edit().putBoolean("paused:"+k,true).commit();details();}));
    button(c,"Deconectează directorul",()->confirm("Deconectezi directorul?","Fișierele rămân pe telefon. Pentru reluare vei alege din nou directorul.",()->async(()->{synchronized(Engine.MUTEX){try(Engine.Db db=new Engine.Db(this)){Vault v=new Vault(this,uri);Engine.recover(db,v,k);db.detach(api().member(),id());}}return true;},v->details())));
   }
  }catch(Exception e){error(e);}
  button(body,"Istoric fișiere",()->history());button(body,"Participanți",()->members());button(body,"Conflicte și decizii AI",()->conflicts());
  if(Arrays.asList("owner","admin").contains(project.optString("role"))){button(body,"Invită prin link",()->async(()->api().post(Engine.route(id(),"invite"),Api.json("role","editor")),code->{String link=Api.ENDPOINT.replace("/api","")+"/invite/"+code;startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,link),"Trimite invitația"));}));button(body,"Invită după nume",()->input("Invită un coleg","Nume de utilizator",name->async(()->api().post(Engine.route(id(),"invitenick"),Api.json("nickname",name,"role","editor")),v->new AlertDialog.Builder(this).setMessage("Invitație trimisă.").setPositiveButton("OK",null).show())));}
  button(body,"Jurnal",()->async(()->api().get(Engine.route(id(),"audit")),logs->{StringBuilder s=new StringBuilder();for(String line:logs.split("\n")){String[] f=line.split("\t");if(f.length>=5)s.append(f[1]).append(" · ").append(f[2]).append(" · ").append(Api.text(android.util.Base64.decode(f[3],android.util.Base64.URL_SAFE))).append('\n');else s.append(line).append('\n');}new AlertDialog.Builder(this).setTitle("Jurnal").setMessage(s.toString()).setPositiveButton("Închide",null).show();}));
  if(!"owner".equals(project.optString("role")))button(body,"Părăsește proiectul",()->confirm("Părăsești proiectul?","Accesul se retrage de pe toate dispozitivele tale. Fișierele locale se păstrează.",()->async(()->api().post(Engine.route(id(),"leave"),Api.json()),v->home())));
 }
 void choose(){pendingId=id();pendingName=project.optString("name");Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION|Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);startActivityForResult(intent,7);}
 @Override protected void onActivityResult(int req,int result,Intent data){super.onActivityResult(req,result,data);if(req==7&&result==RESULT_OK&&data!=null){Uri uri=data.getData();if(uri==null)return;try{int flags=data.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);getContentResolver().takePersistableUriPermission(uri,flags);String id=pendingId,name=pendingName;if(id==null)throw new java.io.IOException("Deschide proiectul și alege directorul din nou.");async(()->{Engine.attach(this,id,name,uri.toString());Engine.syncAll(this);return true;},v->{startFast();details();});}catch(Exception e){error(e);}}}
 void startFast(){if(Build.VERSION.SDK_INT>=33&&checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=0)requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},8);startForegroundService(new Intent(this,SyncService.class));SyncJob.schedule(this);}
 void settings(){screen("Setări","SmartSync AI 2.0.1 · Android");LinearLayout c=card("Sincronizare în fundal","Modul rapid afișează o notificare. Android poate limita lucrul în fundal; după oprire verificarea periodică continuă aproximativ la 15 minute când sistemul permite.");button(c,"Activează modul rapid",()->startFast());button(c,"Oprește modul rapid",()->stopService(new Intent(this,SyncService.class)));
 }
 void history(){screen("Istoric fișiere","Versiunile păstrate pe acest dispozitiv. Restaurarea se publică pentru întregul proiect.");button(body,"Înapoi la proiect",()->details());async(()->{try(Engine.Db db=new Engine.Db(this)){List<JSONObject> rows=db.rows("history","k=?",key());Collections.sort(rows,(a,b)->Long.compare(b.optLong("at"),a.optLong("at")));return rows;}},versions->{int count=0;for(JSONObject v:versions){if(count++>=60)break;String path=v.getString("path"),sha=v.getString("sha");LinearLayout card=card(path,new java.text.SimpleDateFormat("dd.MM HH:mm",Locale.ROOT).format(new Date(v.getLong("at"))));button(card,"Previzualizare",()->async(()->{try(Engine.Db db=new Engine.Db(this)){return preview(db.blob(sha));}},text->new AlertDialog.Builder(this).setTitle(path).setMessage(text).setPositiveButton("Închide",null).show()));if(!project.optString("role").equals("reader"))button(card,"Restaurează această versiune",()->confirm("Restaurezi versiunea?","Fișierul actual se păstrează în istoric. Varianta aleasă va ajunge la toate dispozitivele și toți participanții.",()->async(()->{Engine.restore(this,id(),path,sha);return true;},value->history())));}if(versions.isEmpty())body.addView(text("Istoricul apare după prima sincronizare.",15));});}
 void members(){screen("Participanți",project.optString("name"));button(body,"Înapoi la proiect",()->details());async(()->new JSONArray(api().get(Engine.route(id(),"members"))),list->{for(int n=0;n<list.length();n++){JSONObject m=list.getJSONObject(n);String role=m.getString("role"),user=m.getString("user");LinearLayout c=card(user,role+" · "+m.optString("platform")+" "+m.optString("version"));String actor=project.optString("role");if(!role.equals("owner")&&(actor.equals("owner")||(actor.equals("admin")&&!role.equals("admin")))){
   button(c,"Schimbă rolul",()->{String[] labels=actor.equals("owner")?new String[]{"Administrator","Editor","Cititor"}:new String[]{"Editor","Cititor"};String[] roles=actor.equals("owner")?new String[]{"admin","editor","reader"}:new String[]{"editor","reader"};new AlertDialog.Builder(this).setTitle(user).setItems(labels,(d,i)->async(()->api().post(Engine.route(id(),"member"),Api.json("user",user,"role",roles[i])),v->members())).show();});
   button(c,"Elimină din proiect",()->confirm("Elimini "+user+"?","Accesul se retrage pe toate dispozitivele lui. Copiile deja descărcate rămân la el.",()->async(()->api().post(Engine.route(id(),"member"),Api.json("user",user,"role","remove")),v->members())));
  }}});}
 void conflicts(){screen("Conflicte și decizii AI","Administratorii și autorii pot decide propunerile actuale.");button(body,"Înapoi la proiect",()->details());async(()->{List<JSONObject> local;try(Engine.Db db=new Engine.Db(this)){local=db.rows("conflict","k=?",key());}return new Object[]{local,new JSONArray(api().get(Engine.route(id(),"proposals")))};},result->{
   @SuppressWarnings("unchecked") List<JSONObject> local=(List<JSONObject>)result[0];JSONArray proposals=(JSONArray)result[1];
   for(JSONObject f:local){String p=f.getString("path");LinearLayout c=card(p,"Ambele versiuni sunt păstrate. Alege varianta sau cere o propunere AI.");
    button(c,"Vezi ambele versiuni",()->async(()->{try(Engine.Db db=new Engine.Db(this)){String l=Engine.str(f,"local"),r=Engine.str(f,"remote");return "AL TĂU\n"+(l==null?"[șters]":preview(db.blob(l)))+"\n\nECHIPĂ\n"+(r==null?"[șters]":preview(Engine.fetch(db,api(),id(),r)));}},value->new AlertDialog.Builder(this).setTitle(p).setMessage(value).setPositiveButton("Închide",null).show()));
    for(String choice:new String[]{"remote","local"}){if(choice.equals("local")&&project.optString("role").equals("reader"))continue;button(c,choice.equals("remote")?"Păstrează varianta echipei":"Păstrează varianta mea",()->confirm("Confirmi alegerea?",p,()->async(()->{Engine.resolve(this,id(),p,choice);Engine.syncAll(this);return true;},v->conflicts())));}
    if(Engine.str(f,"base")!=null&&Engine.str(f,"local")!=null&&Engine.str(f,"remote")!=null&&!project.optString("role").equals("reader"))button(c,"Combină cu AI",()->async(()->{Api a=api();try(Engine.Db db=new Engine.Db(this)){String sha=f.getString("local");a.request(Engine.route(id(),"blob/")+sha,"PUT",db.blob(sha));}return new JSONObject(a.post(Engine.route(id(),"propose"),Api.json("path",p,"base",f.getString("base"),"local",f.getString("local"),"remote",f.getString("remote"))));},p1->proposal(p1)));
   }
   for(int n=0;n<proposals.length();n++){JSONObject p=proposals.getJSONObject(n);LinearLayout c=card(p.getString("path"),p.getString("localAuthor")+" + "+p.getString("remoteAuthor")+" · "+p.getString("status"));button(c,"Vezi propunerea AI",()->{try{proposal(p);}catch(Exception e){error(e);}});}
   if(local.isEmpty()&&proposals.length()==0)body.addView(text("Niciun conflict. Fișierele sunt sincronizate automat.",16));
  });}
 String preview(byte[] bytes){String text=Api.text(bytes);return text.length()>12000?text.substring(0,12000)+"\n[previzualizare scurtată]":text;}
 void proposal(JSONObject p)throws Exception {ScrollView scroll=new ScrollView(this);LinearLayout content=new LinearLayout(this);content.setOrientation(1);content.setPadding(dp(20),0,dp(20),0);scroll.addView(content);content.addView(text(p.optString("explanation"),15));TextView candidate=text(p.isNull("content")?"AI nu a confirmat o combinare sigură.":p.getString("content"),14);candidate.setTypeface(android.graphics.Typeface.MONOSPACE);content.addView(candidate);AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle(p.getString("path")).setView(scroll).setNegativeButton("Închide",null);
  if(p.optBoolean("canDecide")){dialog.setNeutralButton("Respinge",(d,n)->decision(p,false));if(!p.isNull("result"))dialog.setPositiveButton("Acceptă",(d,n)->decision(p,true));}dialog.show();}
 void decision(JSONObject p,boolean accept){async(()->{String v=api().post(Engine.route(id(),"decide"),Api.json("id",p.getString("id"),"accept",accept));Engine.syncAll(this);return v;},v->conflicts());}
 @Override public void onBackPressed(){if(project!=null)home();else super.onBackPressed();}
}
