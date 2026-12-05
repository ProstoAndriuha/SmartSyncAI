package ai.smartsync.mobile;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.util.*;

/** Operates only within the persistently granted document tree. Never guesses filesystem paths. */
final class Vault {
 final ContentResolver resolver;final Uri tree,root;
 static final String INTERNAL=".smartsync-";
 Vault(Context c,String uri){resolver=c.getContentResolver();tree=Uri.parse(uri);root=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));}
 static final class Item {final Uri uri;final String name,mime;Item(Uri u,String n,String m){uri=u;name=n;mime=m;}boolean dir(){return DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);}}
 List<Item> children(Uri parent)throws Exception {
  List<Item> out=new ArrayList<>();Uri query=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getDocumentId(parent));
  try(Cursor c=resolver.query(query,new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE},null,null,null)){
   if(c==null)throw new IOException("Directorul nu este accesibil. Alege-l din nou.");
   if(c.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING,false)||c.getExtras().containsKey(DocumentsContract.EXTRA_ERROR))throw new IOException("Directorul încă se încarcă. Se va reîncerca.");
   while(c.moveToNext())out.add(new Item(DocumentsContract.buildDocumentUriUsingTree(tree,c.getString(0)),c.getString(1),c.getString(2)));
  }return out;
 }
 Item child(Uri folder,String name)throws Exception {for(Item i:children(folder))if(i.name.equals(name))return i;return null;}
 static void path(String p)throws IOException {
  if(p.isEmpty()||p.startsWith("/")||p.contains("\\")||p.length()>1024)throw new IOException("Cale invalidă.");
  for(String n:p.split("/",-1))if(n.isEmpty()||n.equals(".")||n.equals("..")||n.startsWith(INTERNAL))throw new IOException("Cale invalidă.");
 }
 Uri parent(String p,boolean create)throws Exception {path(p);Uri current=root;String[] parts=p.split("/");for(int n=0;n<parts.length-1;n++){
   Item next=child(current,parts[n]);if(next==null){if(!create)return null;Uri made=DocumentsContract.createDocument(resolver,current,DocumentsContract.Document.MIME_TYPE_DIR,parts[n]);if(made==null)throw new IOException("Directorul nu a fost creat.");current=made;}
   else {if(!next.dir())throw new IOException("Un fișier ocupă locul directorului.");current=next.uri;}
  }return current;}
 Item find(String p)throws Exception {Uri par=parent(p,false);return par==null?null:child(par,p.substring(p.lastIndexOf('/')+1));}
 byte[] read(Uri uri)throws Exception {return Api.read(resolver.openInputStream(uri),16*1024*1024);}
 byte[] read(String path)throws Exception {Item item=find(path);if(item==null)return null;if(item.dir())throw new IOException("Director în loc de fișier.");return read(item.uri);}
 String hash(String path)throws Exception {byte[] bytes=read(path);return bytes==null?null:Api.hash(bytes);}
 Map<String,String> scan(Engine.Db db)throws Exception {try(Cursor cursor=resolver.query(root,new String[]{DocumentsContract.Document.COLUMN_MIME_TYPE},null,null,null)){if(cursor==null||!cursor.moveToFirst()||!DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(0)))throw new IOException("Directorul nu mai este accesibil. Fișierele de pe server se păstrează.");}
  Map<String,String> files=new LinkedHashMap<>();walk(root,"",files,db,0);return files;}
 void walk(Uri folder,String prefix,Map<String,String> files,Engine.Db db,int depth)throws Exception {
  if(depth>40)throw new IOException("Prea multe niveluri de directoare.");
  for(Item i:children(folder)){
   if(i.name.startsWith(INTERNAL)||i.name.equals(".git")||i.name.equals("node_modules")||i.name.equals(".gradle")||i.name.equals(".idea")||i.name.equals(".smartsync")||i.name.equals("build")||i.name.equals(".DS_Store"))continue;
   String p=prefix+i.name;path(p);
   if(i.dir())walk(i.uri,p+"/",files,db,depth+1);
   else {if(files.size()>=3000)throw new IOException("Maximum 3000 de fișiere într-un proiect.");byte[] bytes=read(i.uri);String sha=db.save(bytes);files.put(p,sha);}
  }
 }
 void remove(Uri uri)throws Exception {if(!DocumentsContract.deleteDocument(resolver,uri))throw new IOException("Fișierul nu a putut fi eliminat.");}
 Uri rename(Uri uri,String name)throws Exception {Uri out=DocumentsContract.renameDocument(resolver,uri,name);if(out==null)throw new IOException("Furnizorul de fișiere nu permite redenumirea sigură.");return out;}
 Uri create(Uri parent,String name,byte[] bytes)throws Exception {
  Uri file=DocumentsContract.createDocument(resolver,parent,"application/octet-stream",name);if(file==null)throw new IOException("Fișierul nu a fost creat.");
  try(OutputStream s=resolver.openOutputStream(file,"rwt")){if(s==null)throw new IOException("Fișierul nu poate fi scris.");s.write(bytes);}
  try(Cursor cursor=resolver.query(file,new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},null,null,null)){if(cursor==null||!cursor.moveToFirst()||!name.equals(cursor.getString(0)))throw new IOException("Numele fișierului este deja ocupat.");}
  if(!Api.hash(read(file)).equals(Api.hash(bytes)))throw new IOException("Verificarea fișierului a eșuat.");return file;
 }
}
