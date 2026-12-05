package smartsync.server;

import static smartsync.server.Store.*;
import static smartsync.server.Server.*;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;

final class Documents {
    private static final int MAX_TEXT = 32 * 1024;
    private static final int MAX_ARCHIVE = 32 * 1024 * 1024;
    private static final Semaphore CONVERSION = new Semaphore(1);
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}_]{2,}");
    private static final Pattern PRIVATE = Pattern.compile("(?i)(credential|password|(^|[._-])secret|\\.env)");
    private final Store store;

    record Source(String path,int ordinal,String content) {}
    Documents(Store store) { this.store=store; }

    static boolean textEligible(String path) {
        if (PRIVATE.matcher(path).find()) return false;
        return path.toLowerCase(Locale.ROOT).matches(".*\\.(py|kt|kts|java|js|jsx|ts|tsx|go|rs|c|cpp|h|cs|php|rb|sql|json|ya?ml|toml|xml|html|css|sh|md|txt|docx)$");
    }
    static String text(byte[] data) throws Exception {
        String value=UTF8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
        if (value.indexOf(0)>=0) throw new IllegalArgumentException("Binary text");
        return value;
    }
    static String vector(String value) {
        float[] data=new float[256];
        var words=WORD.matcher(value.toLowerCase(Locale.ROOT));
        while (words.find()) {
            String word=words.group();
            int hash=word.hashCode();
            data[hash & 255] += hash<0 ? -2 : 2;
            for (int i=0;i+3<=word.length();i++) {
                int gram=word.substring(i,i+3).hashCode()*-1640531527;
                data[gram & 255] += gram<0 ? -0.35 : 0.35;
            }
        }
        var result=new StringBuilder("[");
        for (int i=0;i<data.length;i++) {
            if (i>0) result.append(',');
            result.append(data[i]);
        }
        return result.append(']').toString();
    }

    private static byte[] inspectDocx(byte[] archive,boolean conversion) throws Exception {
        int total=0, entries=0;
        byte[] document=null;
        try (var zip=new ZipInputStream(new ByteArrayInputStream(archive),UTF8)) {
            for (var entry=zip.getNextEntry(); entry!=null; entry=zip.getNextEntry()) {
                String name=entry.getName();
                if (++entries>500 || name.startsWith("/") || name.contains("\\")
                    || List.of(name.split("/")).contains("..") || name.toLowerCase(Locale.ROOT).contains("vbaproject"))
                    throw new IllegalArgumentException("Documentul conține resurse neacceptate.");
                byte[] fragment=zip.readNBytes(MAX_ARCHIVE-total+1);
                total+=fragment.length;
                if (total>MAX_ARCHIVE) throw new IllegalArgumentException("Documentul decomprimat este prea mare.");
                if (name.equals("word/document.xml")) document=fragment;
                if (conversion && (name.endsWith(".xml") || name.endsWith(".rels"))) {
                    String xml=text(fragment);
                    if (xml.contains("<!DOCTYPE") || (name.endsWith(".rels") &&
                        Pattern.compile("(?i)TargetMode\\s*=\\s*['\"]External['\"]").matcher(xml).find()))
                        throw new IllegalArgumentException("Documentul conține legături externe sau declarații XML neacceptate.");
                }
            }
        }
        if (document==null) throw new IllegalArgumentException("Fișierul nu este un document DOCX.");
        return document;
    }

    private static String docxText(byte[] archive) throws Exception {
        byte[] xml=inspectDocx(archive,false);
        var factory=XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD,false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES,false);
        var reader=factory.createXMLStreamReader(new ByteArrayInputStream(xml));
        var result=new StringBuilder();
        try {
            while (reader.hasNext() && result.length()<MAX_TEXT) {
                int event=reader.next();
                if (event==XMLStreamConstants.START_ELEMENT && reader.getLocalName().equals("t")) result.append(reader.getElementText());
                if (event==XMLStreamConstants.END_ELEMENT && reader.getLocalName().equals("p")) result.append('\n');
            }
        } finally { reader.close(); }
        return result.toString();
    }

    void index(Connection db,String project,String path,String sha) throws SQLException {
        update(db,"DELETE FROM fragment WHERE project=? AND path=?",project,path);
        if (sha==null || !textEligible(path)) return;
        boolean docx=path.toLowerCase(Locale.ROOT).endsWith(".docx");
        byte[] source=one(db,r -> r.getBytes(1),
            "SELECT substring(data for ?) FROM object WHERE project=? AND sha=? AND (NOT ? OR octet_length(data)<=?)",
            docx?2*1024*1024:MAX_TEXT,project,sha,docx,2*1024*1024);
        if (source==null) return;
        String content;
        try {
            content=docx?docxText(source):text(source);
        } catch (Exception invalid) { return; }
        content=content.substring(0,Math.min(MAX_TEXT,content.length()));
        for (int start=0;start<content.length();start+=1000) {
            int end=Math.min(start+1150,content.length());
            if (end<content.length() && Character.isHighSurrogate(content.charAt(end-1))) end--;
            int from=start;
            if (from>0 && Character.isLowSurrogate(content.charAt(from))) from++;
            String chunk=content.substring(from,end).strip();
            if (chunk.isBlank() || !WORD.matcher(chunk).find()) continue;
            update(db,"INSERT INTO fragment VALUES (?,?,?,?,?::vector)",project,path,start/1000,chunk,vector(chunk));
        }
    }

    void reindex() throws Exception {
        List<String[]> files=store.read(db -> all(db,r -> new String[]{r.getString(1),r.getString(2),r.getString(3)},
            "SELECT project,path,sha FROM file"));
        for (String[] file : files) store.write(db -> { lockProject(db,file[0]); index(db,file[0],file[1],file[2]); return null; });
    }

    List<Source> retrieve(String project,String query) throws Exception {
        if (query.isBlank() || query.length()>1500) throw new Problem(400,"Introdu o întrebare de cel mult 1500 de caractere.");
        if (!WORD.matcher(query).find()) return List.of();
        String vector=vector(query);
        return store.read(db -> all(db,r -> new Source(r.getString(1),r.getInt(2),r.getString(3)),
            "SELECT path,ordinal,content FROM fragment WHERE project=? AND (embedding <=> ?::vector)<0.93 "
                +"ORDER BY embedding <=> ?::vector LIMIT 5",project,vector,vector));
    }

    byte[] pdf(String project,String path) throws Exception {
        if (!path.toLowerCase(Locale.ROOT).endsWith(".docx")) throw new Problem(400,"Conversia este disponibilă pentru DOCX.");
        byte[] data=store.read(db -> one(db,r -> r.getBytes(1),
            "SELECT o.data FROM file f JOIN object o USING(project,sha) "
                +"WHERE f.project=? AND f.path=? AND octet_length(o.data)<=?",project,path,8*1024*1024));
        if (data==null) throw new Problem(404,"Documentul nu este sincronizat sau depășește 8 MiB.");
        return convertDocx(data);
    }

    byte[] convertDocx(byte[] data) throws Exception {
        if (data.length>8*1024*1024) throw new Problem(413,"Conversia acceptă documente de cel mult 8 MiB.");
        if (!CONVERSION.tryAcquire()) throw new Problem(429,"Se convertește deja un document.");
        Path folder=null;
        try {
            try { inspectDocx(data,true); }
            catch (Exception invalid) { throw new Problem(400,"Document DOCX invalid, prea mare sau cu legături externe."); }
            folder=Files.createTempDirectory("smartsync-docx-");
            Path source=folder.resolve("document.docx");
            Files.write(source,data);
            var process=new ProcessBuilder("/usr/bin/libreoffice","--headless","--norestore",
                "-env:UserInstallation="+folder.resolve("profile").toUri().toASCIIString(),
                "--convert-to","pdf:writer_pdf_Export","--outdir",folder.toString(),source.toString())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(40,TimeUnit.SECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                throw new Problem(503,"Conversia a depășit timpul disponibil.");
            }
            Path pdf=folder.resolve("document.pdf");
            if (process.exitValue()!=0 || !Files.isRegularFile(pdf) || Files.size(pdf)>16*1024*1024)
                throw new Problem(400,"Documentul nu a putut fi convertit.");
            return Files.readAllBytes(pdf);
        } finally {
            if (folder!=null) {
                try (var files=Files.walk(folder)) {
                    for (Path entry : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(entry);
                }
            }
            CONVERSION.release();
        }
    }
}
