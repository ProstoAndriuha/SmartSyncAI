package smartsync.server;

import static smartsync.server.Store.*;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class Server {
    static final Charset UTF8=StandardCharsets.UTF_8;
    static final ObjectMapper JSON=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final Pattern ROUTE=Pattern.compile("/p/([a-z0-9][a-z0-9_-]{0,47})/([a-z]+)(?:/([^/]+))?");
    private static final Semaphore REQUESTS=new Semaphore(30);
    private static final Semaphore TRANSFERS=new Semaphore(6);
    private final Store store;
    private final Security security;
    private final Projects projects;
    private final Documents documents;
    private final Model model;
    private final Deliveries deliveries;

    Server(Store store,Path state) throws Exception {
        this.store=store;
        var config=JSON.readTree(Files.readAllBytes(state.resolve("access.json")));
        documents=new Documents(store);
        security=new Security(store,config,state.resolve("otp.key"));
        projects=new Projects(store,config,documents);
        model=new Model(store,state.resolve("closerouter.key"));
        deliveries=new Deliveries(store,documents);
    }

    static long now() { return Instant.now().getEpochSecond(); }
    static String env(String key,String fallback) { return System.getenv().getOrDefault(key,fallback); }
    public static void main(String[] args) throws Exception {
        Path state=Path.of(env("SMARTSYNC_STATE","state")).toAbsolutePath();
        try (var store=new Store(env("SMARTSYNC_JDBC","jdbc:postgresql://127.0.0.1:5432/smartsync"),
                  env("SMARTSYNC_DB_USER","smartsync_app"),state.resolve("postgres.key"))) {
            if (List.of(args).contains("--migrate")) return;
            var api=new Server(store,state);
            if (List.of(args).contains("--reindex")) { api.documents.reindex(); return; }
            var server=HttpServer.create(new InetSocketAddress(env("SMARTSYNC_BIND","127.0.0.1"),Integer.parseInt(env("SMARTSYNC_PORT","8796"))),64);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/",api::handle);
            try (var cleanup=Executors.newSingleThreadScheduledExecutor()) {
                cleanup.scheduleWithFixedDelay(() -> {
                    try { api.deliveries.removeExpired(); }
                    catch (Exception error) { System.err.println("SmartSync expired file cleanup failed."); }
                }, 0, 1, java.util.concurrent.TimeUnit.HOURS);
                server.start();
            System.out.println("SmartSync "+Runtime.version().feature()+" · PostgreSQL · port "+server.getAddress().getPort());
            try { Thread.currentThread().join(); }
                finally { server.stop(3); }
            }
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var req=new Request(exchange);
            if (!REQUESTS.tryAcquire()) { req.send(429,"Server ocupat. Încearcă din nou."); return; }
            try { route(req); }
            catch (Problem e) { req.send(e.status,e.getMessage()); }
            catch (IllegalArgumentException | com.fasterxml.jackson.core.JsonProcessingException e) {
                req.send(400,"Cerere invalidă.");
            }
            catch (IOException disconnected) { }
            catch (Exception e) {
                // Bodies, authorization and invitation URLs do not appear in logs.
                System.err.println("SmartSync request failed: "+e.getClass().getSimpleName());
                if (e instanceof java.sql.SQLException sql) System.err.println("Database SQLSTATE: "+sql.getSQLState());
                req.send(500,"Operația nu a putut fi finalizată.");
            } finally { REQUESTS.release(); }
        }
    }
    private static void personal(Security.Identity identity) {
        if (!identity.personal()) throw new Problem(403,"Intră într-un cont personal.");
    }
    private static void manager(String role) { if (!Set.of("owner","admin").contains(role)) throw new Problem(403,"Permis administratorului."); }
    private static void owner(String role) { if (!role.equals("owner")) throw new Problem(403,"Permis doar proprietarului."); }
    private static void editor(String role) { if (role.equals("reader")) throw new Problem(403,"Acces doar pentru citire."); }

    private void route(Request req) throws Exception {
        if (req.get() && req.path.equals("/health")) {
            store.read(db -> one(db,r -> r.getInt(1),"SELECT 1"));
            req.send(200,"SmartSync AI\n");
            return;
        }
        if (req.get() && req.path.startsWith("/invite/")) {
            String code=req.path.substring(8);
            if (!Security.TOKEN.matcher(code).matches()) throw new Problem(404,"Invitație invalidă.");
            req.exchange.getResponseHeaders().set("Content-Security-Policy","default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'");
            String page="""
                <!doctype html><html lang="ro"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                <title>Invitație SmartSync AI</title>
                <style>body{font:17px system-ui;background:#10131a;color:#e8e9f2;margin:40px auto;padding:0 20px;max-width:38rem}
                a{display:inline-block;background:#8365df;color:#fff;padding:.7rem 1rem;border-radius:.55rem;text-decoration:none}
                code{word-break:break-all}</style><h1>Invitație SmartSync AI</h1>
                <p><a href="smartsync://invite/%s">Deschide în SmartSync AI</a></p>
                <p>Poți copia și codul în Proiecte → Folosește o invitație.</p><code>%s</code></html>
                """.formatted(code,code);
            req.reply(200,page.getBytes(UTF8),"text/html; charset=utf-8");
            return;
        }
        if (req.post() && (req.path.equals("/auth/login") || req.path.equals("/auth/register"))) {
            String username,password,code="";
            if (req.jsonBody()) {
                var fields=req.json(4096);
                username=fields.path("username").asText(); password=fields.path("password").asText();
                code=fields.path("otp").asText();
            } else {
                String[] fields=req.text(4096).split("\n",2);
                if (fields.length!=2) throw new Problem(400,"Date de autentificare incomplete.");
                username=fields[0]; password=fields[1];
            }
            req.send(200,security.login(username,password,code,req.path.endsWith("/register")));
            return;
        }
        if (req.get() && (req.path.equals("/share") || req.path.startsWith("/share/"))) {
            try {
                publicDelivery(req);
            } catch (Problem problem) {
                deliveryPage(req,problem.status,"Fișier indisponibil", "<p>"+html(problem.getMessage())+"</p>"+deliveryForm());
            } catch (IllegalArgumentException invalidCode) {
                deliveryPage(req,404,"Fișier indisponibil","<p>Verifică și încearcă din nou codul fișierului.</p>"+deliveryForm());
            }
            return;
        }
        var user=security.authenticate(req.exchange.getRequestHeaders().getFirst("Authorization"));
        if (req.post() && req.path.equals("/deliveries")) {
            personal(user);
            if (!TRANSFERS.tryAcquire()) throw new Problem(429,"Transferurile sunt ocupate.");
            try {
                var headers=req.exchange.getRequestHeaders();
                String file=headers.getFirst("X-SmartSync-Name");
                String mode=headers.getFirst("X-SmartSync-Format");
                if (file==null || file.length()>1024 || mode==null) throw new Problem(400,"Alege un fișier.");
                var receipt=deliveries.create(user,decode(file),mode,req.body(Projects.MAX_FILE));
                req.reply(200,JSON.writeValueAsBytes(receipt),"application/json");
            } finally { TRANSFERS.release(); }
            return;
        }
        if (req.post() && req.path.equals("/deliveries/revoke")) {
            personal(user);
            deliveries.revoke(user,Deliveries.normalize(req.value("code",256)));
            req.send(200,"");
            return;
        }
        if (req.path.equals("/projects") && req.get()) {
            var list=projects.list(user);
            req.result(list,list.stream().map(p -> p.id()+"\t"+encode(p.name())+"\t"+(p.role().equals("admin") && !"2".equals(req.exchange.getRequestHeaders().getFirst("X-SmartSync-Protocol"))?"editor":p.role())).collect(Collectors.joining("\n")));
            return;
        }
        if (req.path.startsWith("/auth/") || req.path.startsWith("/projects/") || req.path.startsWith("/invitations")) {
            personal(user);
            String method=req.exchange.getRequestMethod();
            switch (method+" "+req.path) {
                case "POST /auth/logout" -> {
                    store.write(db -> { update(db,"DELETE FROM session WHERE token=?",user.session()); audit(db,null,user.user(),"logout","");return null; });
                    req.send(200,"");
                }
                case "GET /auth/totp" -> req.send(200,security.otpStatus(user));
                case "POST /auth/totp/start" -> req.send(200,security.prepareOtp(user));
                case "POST /auth/totp/confirm" -> req.send(200,String.join("\n",security.activateOtp(user,req.value("code",128).strip())));
                case "POST /auth/totp/disable" -> {
                    security.disableOtp(user,req.value("code",128).strip()); req.send(200,"");
                }
                case "POST /projects/create" -> req.send(200,projects.create(user,req.value("name",4096).strip()));
                case "POST /projects/join" -> req.send(200,projects.useLink(user,req.value("code",1024).strip()));
                case "GET /invitations" -> {
                    var inbox=projects.inbox(user);
                    req.result(inbox,inbox.stream().map(i -> i.id()+"\t"+encode(i.name())+"\t"+i.sender()+"\t"+i.role())
                        .collect(Collectors.joining("\n")));
                }
                case "POST /invitations/accept", "POST /invitations/decline" ->
                    req.send(200,projects.answerInvite(user,req.value("id",256),req.path.endsWith("/accept")));
                default -> throw new Problem(404,"Resursă indisponibilă.");
            }
            return;
        }
        var match=ROUTE.matcher(req.path);
        if (!match.matches()) throw new Problem(404,"Resursă indisponibilă.");
        String project=match.group(1), action=match.group(2), extra=match.group(3);
        String role=user.roles().get(project);
        if (role==null) throw new Problem(404,"Proiect indisponibil.");
        if ("blob".equals(action) && extra!=null && Projects.HASH.matcher(extra).matches()) {
            if (!TRANSFERS.tryAcquire()) throw new Problem(429,"Transferurile sunt ocupate.");
            try {
                if (req.get()) req.reply(200,projects.download(project,extra),"application/octet-stream");
                else if (req.exchange.getRequestMethod().equals("PUT")) {
                    editor(role); projects.upload(project,user,extra,req.body(Projects.MAX_FILE)); req.send(200,"");
                } else throw new Problem(405,"Metodă indisponibilă.");
            } finally { TRANSFERS.release(); }
            return;
        }
        if (extra!=null) throw new Problem(404,"Resursă indisponibilă.");
        String method=req.exchange.getRequestMethod();
        switch (method+" "+action) {
            case "GET clients" -> {
                manager(role);
                var clients=projects.clients(project);
                req.send(200,clients.stream().map(c -> c.user()+"\t"+c.version()+"\t"+c.platform()+"\t"+c.state()+"\t"+c.seen()).collect(Collectors.joining("\n")));
            }
            case "POST status" -> {
                personal(user);
                var form=req.json(1024);
                projects.clientStatus(project,user,form.path("version").asText(),form.path("platform").asText(),form.path("state").asText());
                req.send(200,"");
            }
            case "GET state" -> {
                req.reply(200,JSON.writeValueAsBytes(projects.state(project)),"application/json");
            }
            case "GET members" -> {
                req.reply(200,JSON.writeValueAsBytes(projects.members(project)),"application/json");
            }
            case "POST member" -> {
                personal(user); manager(role);
                var form=req.json(2048);
                projects.changeMember(project,user,form.path("user").asText(),form.path("role").asText());
                req.send(200,"");
            }
            case "GET proposals" -> {
                req.reply(200,JSON.writeValueAsBytes(projects.proposals(project,user)),"application/json");
            }
            case "POST propose" -> {
                personal(user); editor(role);
                var form=req.json(4096);
                String path=Projects.filePath(form.path("path").asText());
                String base=form.path("base").asText(),local=form.path("local").asText(),remote=form.path("remote").asText();
                if (!Projects.HASH.matcher(base).matches() || !Projects.HASH.matcher(local).matches() || !Projects.HASH.matcher(remote).matches())
                    throw new Problem(400,"Versiuni invalide.");
                var proposal=projects.prepareProposal(project,user,path,base,local,remote);
                if (proposal==null) {
                    var result=model.merge(project,path,base,local,remote,user.user());
                    proposal=projects.propose(project,user,path,base,local,remote,result,model.explanation(project,path,base,local,remote));
                }
                req.reply(200,JSON.writeValueAsBytes(proposal),"application/json");
            }
            case "POST decide" -> {
                personal(user); editor(role);
                var form=req.json(2048);
                if (!form.path("accept").isBoolean()) throw new Problem(400,"Decizie invalidă.");
                req.send(200,Long.toString(projects.decide(project,user,form.path("id").asText(),form.path("accept").asBoolean())));
            }
            case "GET manifest" -> {
                var head=projects.snapshot(project);
                var lines=new StringBuilder().append(head.revision());
                head.files().forEach((path,sha) -> lines.append('\n').append(encode(path)).append('\t').append(sha));
                req.result(head,lines.toString());
            }
            case "GET history" -> {
                var history=projects.history(project);
                req.result(history,history.stream().map(h -> h.id()+"\t"+h.date()+"\t"+h.author()+"\t"+h.count()).collect(Collectors.joining("\n")));
            }
            case "GET audit" -> {
                var logs=projects.auditTrail(project);
                req.result(logs,logs.stream().map(e -> e.date()+"\t"+e.user()+"\t"+e.kind()+"\t"+encode(e.detail())).collect(Collectors.joining("\n")));
            }
            case "GET locks" -> {
                var locks=projects.locks(project);
                req.result(locks,locks.stream().map(lock -> encode(lock.path())+"\t"+lock.owner()+"\t"+lock.expires()+"\t"+lock.kind()).collect(Collectors.joining("\n")));
            }
            case "POST delete" -> {
                personal(user); owner(role);
                projects.delete(project,user); req.send(200,"");
            }
            case "POST leave" -> {
                if (!user.personal()) throw new Problem(403,"Intră în contul personal.");
                projects.leave(project,user); req.send(200,"");
            }
            case "POST edit" -> {
                editor(role);
                var form=req.json(4096);
                var hold=projects.startEdit(project,user,form.path("path").asText(),form.path("sha").asText());
                req.reply(200,JSON.writeValueAsBytes(hold),"application/json");
            }
            case "POST lock", "POST unlock", "POST finish" -> {
                editor(role);
                projects.lock(project,user,req.value("path",4096),!action.equals("lock"), action.equals("unlock"));
                req.send(200,"");
            }
            case "POST invite" -> {
                manager(role); req.send(200,projects.inviteLink(project,user,req.jsonBody()?req.json(1024).path("role").asText("editor"):"editor"));
            }
            case "POST invitenick" -> {
                manager(role);
                var values=req.json(2048);
                projects.inviteNickname(project,user,values.path("nickname").asText(),values.path("role").asText("editor"));
                req.send(200,"");
            }
            case "POST commit" -> {
                editor(role);
                Map<String,String> edits=new LinkedHashMap<>();
                long revision;
                boolean editing=false;
                if (req.jsonBody()) {
                    var input=req.json(5*1024*1024);
                    var base=input.path("revision");
                    if (!base.isIntegralNumber() || !input.path("files").isObject()) throw new Problem(400,"Versiune invalidă.");
                    revision=base.asLong();
                    editing=input.path("editing").asBoolean(false);
                    input.path("files").properties().forEach(e -> edits.put(e.getKey(),e.getValue().isNull()?null:e.getValue().asText()));
                } else {
                    var lines=req.text(5*1024*1024).split("\n");
                    revision=Long.parseLong(lines[0]);
                    for (int i=1;i<lines.length;i++) {
                        var fields=lines[i].split("\t",-1);
                        if (fields.length!=2) throw new Problem(400,"Versiune invalidă.");
                        String path=decode(fields[0]);
                        if (edits.containsKey(path)) throw new Problem(400,"Cale duplicată.");
                        edits.put(path,fields[1].equals("-")?null:fields[1]);
                    }
                }
                req.send(200,Long.toString(projects.commit(project,user,revision,edits,editing)));
            }
            case "POST merge" -> {
                editor(role);
                String[] fields;
                if (req.jsonBody()) {
                    var input=req.json(4096);
                    fields=new String[]{input.path("path").asText(),input.path("base").asText(),input.path("local").asText(),input.path("remote").asText()};
                } else {
                    fields=req.text(4096).split("\n");
                    if (fields.length==4) fields[0]=decode(fields[0]);
                }
                if (fields.length!=4 || !Projects.HASH.matcher(fields[1]).matches() ||
                    !Projects.HASH.matcher(fields[2]).matches() || !Projects.HASH.matcher(fields[3]).matches())
                    throw new Problem(400,"Versiuni invalide.");
                var result=model.merge(project,Projects.filePath(fields[0]),fields[1],fields[2],fields[3],user.user());
                req.send(200,result==null?"review":"merged\n"+result);
            }
            case "POST conflictinfo" -> {
                var input=req.json(4096);
                req.send(200,model.explanation(project,Projects.filePath(input.path("path").asText()),
                    input.path("base").asText(),input.path("local").asText(),input.path("remote").asText()));
            }
            case "POST repair" -> {
                editor(role);
                var form=req.json(78000);
                String path=Projects.filePath(form.path("path").asText());
                String original=form.path("content").asText();
                String sha=form.path("sha").asText();
                if (!Projects.HASH.matcher(sha).matches() || !Security.hash(original).equals(sha))
                    throw new Problem(400,"Conținutul fișierului nu corespunde versiunii selectate.");
                projects.requireEditableFile(project,user,path);
                var correction=model.repair(path,original,form.path("instruction").asText());
                store.write(db -> { audit(db,project,user.user(),"repair_preview",path);return null; });
                req.reply(200,JSON.writeValueAsBytes(correction),"application/json");
            }
            case "POST ask" -> {
                String question=req.value("question",8000).strip();
                var sources=documents.retrieve(project,question);
                String answer=model.answer(question,sources);
                store.write(db -> { audit(db,project,user.user(),"assistant","");return null; });
                req.result(Map.of("text",answer,"sources",sources.stream().map(Documents.Source::path).distinct().toList()),answer);
            }
            case "POST pdf" -> {
                String path=Projects.filePath(req.value("path",4096));
                var content=documents.pdf(project,path);
                store.write(db -> { audit(db,project,user.user(),"pdf",path);return null; });
                req.reply(200,content,"application/pdf");
            }
            default -> throw new Problem(404,"Resursă indisponibilă.");
        }
    }

    private void publicDelivery(Request req) throws Exception {
        if (req.path.equals("/share") || req.path.equals("/share/")) {
            String query=req.exchange.getRequestURI().getRawQuery();
            if (query!=null && query.startsWith("code=")) {
                String code=Deliveries.normalize(java.net.URLDecoder.decode(query.substring(5),UTF8));
                req.exchange.getResponseHeaders().set("Location","/smartsync/share/"+code);
                req.send(303,"");
                return;
            }
            deliveryPage(req,200,"Descarcă un fișier SmartSync",deliveryForm());
            return;
        }
        String[] route=req.path.substring("/share/".length()).split("/",-1);
        String code=Deliveries.normalize(route[0]);
        if (route.length==2 && route[1].equals("download")) {
            if (!TRANSFERS.tryAcquire()) throw new Problem(429,"Transferurile sunt ocupate.");
            try {
                var file=deliveries.download(code);
                String filename=java.net.URLEncoder.encode(file.name(),UTF8).replace("+","%20");
                req.exchange.getResponseHeaders().set("Content-Disposition",
                    "attachment; filename=\"download\"; filename*=UTF-8''"+filename);
                req.reply(200,file.data(),"application/octet-stream");
            } finally { TRANSFERS.release(); }
        } else if (route.length==1) {
            var info=deliveries.info(code);
            String date=Instant.ofEpochSecond(info.expires()).toString();
            deliveryPage(req,200,"Fișier trimis prin SmartSync",
                "<p><strong>"+html(info.name())+"</strong></p><p>"+ info.bytes()+
                " octeți · expiră la <time datetime=\""+date+"\">"+date.replace("T"," ").replace("Z"," UTC")+
                "</time></p><a class=\"button\" href=\"/smartsync/share/"+code+"/download\">Descarcă fișierul</a>");
        } else throw new Problem(404,"Fișier indisponibil.");
    }

    private static String html(String value) {
        return value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");
    }
    private static String deliveryForm() {
        return """
            <form action="/smartsync/share/" method="get">
              <label for="code">Codul fișierului</label>
              <input id="code" name="code" required maxlength="24" autocomplete="off">
              <button type="submit">Deschide fișierul</button>
            </form>""";
    }
    private static void deliveryPage(Request req,int status,String title,String content) throws IOException {
        var headers=req.exchange.getResponseHeaders();
        headers.set("Content-Security-Policy","default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'");
        headers.set("X-Robots-Tag","noindex, nofollow");
        String page="""
            <!doctype html><html lang="ro"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>%s</title><style>
            :root{color-scheme:dark}body{font:17px system-ui;background:#10131a;color:#e8e9f2;margin:40px auto;padding:0 20px;max-width:38rem}
            input{padding:.7rem;margin:.5rem 0;width:min(100%%,20rem);font:inherit}label,input{display:block}
            button,.button{display:inline-block;background:#7657cd;color:#fff;padding:.7rem 1rem;border:0;border-radius:.55rem;font:inherit;text-decoration:none}
            p{overflow-wrap:anywhere}</style><h1>%s</h1>%s</html>
            """.formatted(title,title,content);
        req.reply(status,page.getBytes(UTF8),"text/html; charset=utf-8");
    }

    static String encode(String value) { return Base64.getUrlEncoder().encodeToString(value.getBytes(UTF8)); }
    static String decode(String value) { return new String(Base64.getUrlDecoder().decode(value),UTF8); }

    private static final class Request {
        final HttpExchange exchange;
        final String path;
        Request(HttpExchange exchange) { this.exchange=exchange; this.path=exchange.getRequestURI().getRawPath(); }
        boolean get() { return exchange.getRequestMethod().equals("GET"); }
        boolean post() { return exchange.getRequestMethod().equals("POST"); }
        boolean jsonBody() {
            String type=exchange.getRequestHeaders().getFirst("Content-Type");
            return type!=null && type.startsWith("application/json");
        }
        byte[] body(int cap) throws IOException {
            String size=exchange.getRequestHeaders().getFirst("Content-Length");
            if (size!=null && Long.parseLong(size)>cap) throw new Problem(413,"Cerere prea mare.");
            byte[] bytes=exchange.getRequestBody().readNBytes(cap+1);
            if (bytes.length>cap) throw new Problem(413,"Cerere prea mare.");
            return bytes;
        }
        String text(int cap) throws IOException { return new String(body(cap),UTF8); }
        ObjectNode json(int cap) throws IOException {
            if (!(JSON.readTree(body(cap)) instanceof ObjectNode fields)) throw new Problem(400,"Cerere JSON invalidă.");
            return fields;
        }
        String value(String field,int cap) throws IOException {
            return jsonBody()?json(cap).path(field).asText():text(cap);
        }
        void send(int status,String text) throws IOException { reply(status,text.getBytes(UTF8),"text/plain; charset=utf-8"); }
        void result(Object data,String legacy) throws IOException {
            if ("application/json".equals(exchange.getRequestHeaders().getFirst("Accept")))
                reply(200,JSON.writeValueAsBytes(data),"application/json");
            else send(200,legacy);
        }
        void reply(int status,byte[] bytes,String type) throws IOException {
            var head=exchange.getResponseHeaders();
            head.set("Cache-Control","no-store");
            head.set("Referrer-Policy","no-referrer");
            head.set("Content-Type",type);
            head.set("X-Content-Type-Options","nosniff");
            exchange.sendResponseHeaders(status,bytes.length==0?-1:bytes.length);
            if (bytes.length>0) exchange.getResponseBody().write(bytes);
        }
    }
}
