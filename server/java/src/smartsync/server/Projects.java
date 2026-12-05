package smartsync.server;

import static smartsync.server.Store.*;
import static smartsync.server.Server.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

final class Projects {
    static final int MAX_FILE = 16 * 1024 * 1024;
    private static final long QUOTA = 512L * 1024 * 1024;
    private static final long EDIT_SECONDS = 600;
    private static final long SAVE_SECONDS = 60;
    private static final Set<String> IGNORED = Set.of(".git",".gradle",".idea","node_modules","build",".smartsync");
    private static final Pattern DEVICE = Pattern.compile("(?i)(con|prn|aux|nul|com[1-9¹²³]|lpt[1-9¹²³])");
    static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private final Store store;
    private final JsonNode legacy;
    private final Documents documents;

    record Member(String user,String role,String version,String platform,String state,long seen) {}
    record State(Manifest manifest,List<History> history,List<EditLock> locks,List<AppliedMerge> approvals) {}
    record AppliedMerge(String path,String local,String remote,String result,long revision,String actor) {}
    record Proposal(String id,String path,String base,String local,String remote,String result,String content,
        String explanation,String localAuthor,String remoteAuthor,long created,String status,boolean canDecide) {}

    record ClientStatus(String user,String version,String platform,String state,long seen) {}
    record Manifest(long revision, Map<String,String> files) {}
    record Project(String id,String name,String role) {}
    record EditLock(String path,String owner,long expires,String kind) {}
    record Invitation(String id,String name,String sender,String role,long expires) {}
    record Event(String user,String kind,String detail,long date) {}
    record History(long id,long date,String author,int count) {}

    Projects(Store store, JsonNode config, Documents documents) {
        this.store=store; this.legacy=config.path("projects"); this.documents=documents;
    }

    static String filePath(String path) {
        if (path.getBytes(UTF8).length>1024 || path.codePoints().anyMatch(c -> c<32 || "\\:*?\"<>|".indexOf(c)>=0))
            throw new Problem(400,"Această cale nu poate fi sincronizată.");
        for (var part : path.split("/",-1)) {
            String stem = part.split("\\.",2)[0];
            if (part.isEmpty() || part.equals(".") || part.endsWith(".") || part.endsWith(" ")
                || IGNORED.contains(part.toLowerCase(Locale.ROOT)) || DEVICE.matcher(stem).matches()
                || part.getBytes(UTF8).length>255) throw new Problem(400,"Această cale nu poate fi sincronizată.");
        }
        return path;
    }

    List<Project> list(Security.Identity user) throws Exception {
        if (!user.personal()) return user.roles().entrySet().stream()
            .map(e -> new Project(e.getKey(),legacy.path(e.getKey()).asText(),e.getValue())).toList();
        return store.read(db -> all(db,r -> new Project(r.getString(1),r.getString(2),r.getString(3)),
            "SELECT p.project,p.name,m.role FROM team_project p JOIN team_member m USING(project) WHERE m.account=? ORDER BY p.name",user.user()));
    }

    String create(Security.Identity user,String name) throws Exception {
        if (name.isBlank() || name.length()>80 || name.codePoints().anyMatch(Character::isISOControl))
            throw new Problem(400,"Introdu un nume de cel mult 80 de caractere.");
        String id="p-"+java.util.HexFormat.of().formatHex(Security.randomBytes(12));
        return store.write(db -> {
            update(db,"INSERT INTO team_project VALUES (?,?)",id,name.strip());
            update(db,"INSERT INTO team_member VALUES (?,?,?)",id,user.user(),"owner");
            audit(db,id,user.user(),"create","");
            return id;
        });
    }

    private static String currentRole(Connection db,String project,Security.Identity user) throws SQLException {
        String role=user.personal()?one(db,r -> r.getString(1),
            "SELECT role FROM team_member WHERE project=? AND account=?",project,user.user()):user.roles().get(project);
        if (role==null) throw new Problem(404,"Proiect indisponibil.");
        return role;
    }

    private static void requireEditor(Connection db,String project,Security.Identity user) throws SQLException {
        if (!Set.of("owner","admin","editor").contains(currentRole(db,project,user)))
            throw new Problem(403,"Acces doar pentru citire.");
    }

    private static void requireManager(Connection db,String project,Security.Identity user) throws SQLException {
        if (!Set.of("owner","admin").contains(currentRole(db,project,user)))
            throw new Problem(403,"Permis administratorului.");
    }

    List<Member> members(String project) throws Exception {
        return store.read(db -> all(db,r -> new Member(r.getString(1),r.getString(2),r.getString(3),
            r.getString(4),r.getString(5),r.getLong(6)),
            "SELECT m.account,m.role,COALESCE(c.version,''),COALESCE(c.platform,''),COALESCE(c.state,'unknown'),COALESCE(c.seen,0) " +
            "FROM team_member m LEFT JOIN client_status c ON c.project=m.project AND c.account=m.account WHERE m.project=? ORDER BY m.role='owner' DESC,m.account",project));
    }

    void changeMember(String project,Security.Identity user,String target,String requested) throws Exception {
        if (!Security.USER.matcher(target).matches() || !Set.of("admin","editor","reader","remove").contains(requested))
            throw new Problem(400,"Membru sau rol invalid.");
        store.write(db -> {
            lockProject(db,project);
            String actor=currentRole(db,project,user);
            if (!Set.of("owner","admin").contains(actor)) throw new Problem(403,"Permis administratorului.");
            String role=one(db,r -> r.getString(1),"SELECT role FROM team_member WHERE project=? AND account=?",project,target);
            if (role==null) throw new Problem(404,"Membrul nu mai este în proiect.");
            if (role.equals("owner")) throw new Problem(409,"Proprietarul nu poate fi eliminat sau retrogradat.");
            if (!actor.equals("owner") && (role.equals("admin") || requested.equals("admin")))
                throw new Problem(403,"Doar proprietarul gestionează administratorii.");
            if (requested.equals("remove")) {
                update(db,"DELETE FROM team_member WHERE project=? AND account=?",project,target);
                update(db,"DELETE FROM client_status WHERE project=? AND account=?",project,target);
                update(db,"DELETE FROM nick_invite WHERE project=? AND recipient=?",project,target);
            } else update(db,"UPDATE team_member SET role=? WHERE project=? AND account=?",requested,project,target);
            if (requested.equals("remove") || requested.equals("reader"))
                update(db,"DELETE FROM file_lock WHERE project=? AND actor=?",project,target);
            audit(db,project,user.user(),"member_"+requested,target);
            return null;
        });
    }

    State state(String project) throws Exception {
        return store.read(db -> new State(snapshot(db,project),
            all(db,r -> new History(r.getLong(1),r.getLong(2),r.getString(3),r.getInt(4)),
                "SELECT id,date,author,changes FROM revision WHERE project=? ORDER BY id DESC LIMIT 60",project),
            all(db,r -> new EditLock(r.getString(1),r.getString(2),r.getLong(3),r.getString(4)),
                "SELECT path,actor,expires,kind FROM file_lock WHERE project=? AND expires>? ORDER BY path",project,now()),
            all(db,r -> new AppliedMerge(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getLong(5),r.getString(6)),
                "SELECT path,local,remote,result,applied_revision,decided_by FROM merge_proposal WHERE project=? AND status='applied' ORDER BY decided_at DESC LIMIT 100",project)));
    }

    private Proposal proposal(Connection db,String project,String id,Security.Identity user) throws Exception {
        String role=currentRole(db,project,user);
        return one(db,r -> {
            String remote=r.getString(5), result=r.getString(6);
            String head=one(db,row -> row.getString(1),"SELECT sha FROM file WHERE project=? AND path=?",project,r.getString(2));
            String status=r.getString(11);
            boolean pending=status.equals("pending") && Objects.equals(head,remote);
            boolean allowed=Set.of("owner","admin","editor").contains(role) &&
                (Set.of("owner","admin").contains(role) || user.user().equals(r.getString(8)) || user.user().equals(r.getString(9)));
            byte[] content=result==null?null:one(db,row -> row.getBytes(1),"SELECT data FROM object WHERE project=? AND sha=?",project,result);
            return new Proposal(r.getString(1),r.getString(2),r.getString(3),r.getString(4),remote,result,
                content==null?null:new String(content,UTF8),r.getString(7),r.getString(8),r.getString(9),r.getLong(10),
                status.equals("pending")&&!pending?"stale":status,pending&&allowed);
        },"SELECT id,path,base,local,remote,result,explanation,local_author,remote_author,created,status FROM merge_proposal WHERE project=? AND id=?",project,id);
    }

    List<Proposal> proposals(String project,Security.Identity user) throws Exception {
        return store.read(db -> {
            currentRole(db,project,user);
            var ids=all(db,r -> r.getString(1),"SELECT id FROM merge_proposal WHERE project=? ORDER BY created DESC LIMIT 50",project);
            var result=new java.util.ArrayList<Proposal>();
            for (String id:ids) result.add(proposal(db,project,id,user));
            return result;
        });
    }

    private static String matchingProposal(Connection db,String project,String path,String base,String local,String remote,String author) throws SQLException {
        return one(db,r -> r.getString(1),"SELECT id FROM merge_proposal WHERE project=? AND path=? AND base=? AND local=? AND remote=? AND local_author=?",
            project,path,base,local,remote,author);
    }

    private static void validateProposalInputs(Connection db,String project,String path,String base,String local,String remote) throws SQLException {
        String head=one(db,r -> r.getString(1),"SELECT sha FROM file WHERE project=? AND path=?",project,path);
        if (!Objects.equals(head,remote)) throw new Problem(409,"Fișierul s-a schimbat. Recalculează propunerea.");
        if (one(db,r -> true,"SELECT 1 FROM revision_file f JOIN revision r ON r.id=f.revision "
            +"WHERE r.project=? AND f.path=? AND (f.before=? OR f.after=?) LIMIT 1",project,path,base,base)==null ||
            one(db,r -> true,"SELECT 1 FROM object WHERE project=? AND sha=?",project,local)==null)
            throw new Problem(400,"Versiunile propunerii nu sunt disponibile pentru acest fișier.");
    }

    Proposal prepareProposal(String project,Security.Identity user,String path,String base,String local,String remote) throws Exception {
        return store.read(db -> {
            requireEditor(db,project,user);
            String existing=matchingProposal(db,project,path,base,local,remote,user.user());
            if (existing!=null) return proposal(db,project,existing,user);
            validateProposalInputs(db,project,path,base,local,remote);
            return null;
        });
    }

    Proposal propose(String project,Security.Identity user,String path,String base,String local,String remote,String candidate,String explanation) throws Exception {
        return store.write(db -> {
            lockProject(db,project);
            requireEditor(db,project,user);
            String existing=matchingProposal(db,project,path,base,local,remote,user.user());
            if (existing!=null) return proposal(db,project,existing,user);
            validateProposalInputs(db,project,path,base,local,remote);
            String result=null;
            if (candidate!=null) {
                byte[] bytes=candidate.getBytes(UTF8);
                result=Security.hash(bytes);
                update(db,"INSERT INTO object VALUES(?,?,?) ON CONFLICT DO NOTHING",project,result,bytes);
            }
            String author=one(db,r -> r.getString(1),"SELECT r.author FROM revision r JOIN revision_file f ON f.revision=r.id WHERE r.project=? AND f.path=? AND f.after=? ORDER BY r.id DESC LIMIT 1",project,path,remote);
            String id=Security.random(18);
            update(db,"INSERT INTO merge_proposal(id,project,path,base,local,remote,result,explanation,local_author,remote_author,created) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                id,project,path,base,local,remote,result,explanation,user.user(),author==null?"":author,now());
            audit(db,project,user.user(),"merge_proposed",path);
            return proposal(db,project,id,user);
        });
    }

    long decide(String project,Security.Identity user,String id,boolean accept) throws Exception {
        return store.write(db -> {
            lockProject(db,project);
            requireEditor(db,project,user);
            Proposal p=proposal(db,project,id,user);
            if (p==null) throw new Problem(404,"Propunerea nu există.");
            String role=currentRole(db,project,user);
            if (!Set.of("owner","admin").contains(role) && !user.user().equals(p.localAuthor()) && !user.user().equals(p.remoteAuthor()))
                throw new Problem(403,"Decizia aparține administratorului sau autorilor.");
            if (p.status().equals(accept?"applied":"rejected")) {
                Long decided=one(db,r -> (Long)r.getObject(1),"SELECT decided_revision FROM merge_proposal WHERE id=?",id);
                if (decided!=null) return decided;
                long previous=snapshot(db,project).revision();
                update(db,"UPDATE merge_proposal SET decided_revision=? WHERE id=?",previous,id);
                return previous;
            }
            if (!p.canDecide()) throw new Problem(409,"Versiunea s-a schimbat sau propunerea a fost deja decisă.");
            long revision=snapshot(db,project).revision();
            if (accept) {
                if (p.result()==null) throw new Problem(409,"AI nu a confirmat o combinare sigură.");
                update(db,"DELETE FROM file_lock WHERE project=? AND path=? AND kind='autosave' AND actor=?",
                    project,p.path(),p.remoteAuthor());
                revision=commitLocked(db,project,user,revision,Map.of(p.path(),p.result()),false);
            }
            update(db,"UPDATE merge_proposal SET status=?,decided_by=?,decided_at=?,applied_revision=?,decided_revision=? WHERE id=?",
                accept?"applied":"rejected",user.user(),now(),accept?revision:null,revision,id);
            audit(db,project,user.user(),accept?"merge_accepted":"merge_rejected",p.path());
            return revision;
        });
    }

    List<ClientStatus> clients(String project) throws Exception {
        return store.read(db -> all(db,r -> new ClientStatus(r.getString(1),r.getString(2),
            r.getString(3),r.getString(4),r.getLong(5)),
            "SELECT m.account,COALESCE(c.version,''),COALESCE(c.platform,''),COALESCE(c.state,'unknown'),COALESCE(c.seen,0) " +
            "FROM team_member m LEFT JOIN client_status c ON c.project=m.project AND c.account=m.account " +
            "WHERE m.project=? ORDER BY m.account", project));
    }

    void clientStatus(String project,Security.Identity user,String version,String platform,String state) throws Exception {
        if (!version.matches("[0-9]+\\.[0-9]+\\.[0-9]+") || version.length()>30 ||
            !Set.of("Windows","macOS","Linux","Android","Other").contains(platform) ||
            !Set.of("connecting","disconnected","scanning","synchronizing","ready","conflict","blocked","network_error","folder_error","access_error","sync_error").contains(state))
            throw new Problem(400,"Diagnostic invalid.");
        store.write(db -> {
            lockProject(db,project);
            if (one(db,r -> true,"SELECT 1 FROM team_member WHERE project=? AND account=?",project,user.user())==null)
                throw new Problem(404,"Proiect indisponibil.");
            ClientStatus old=one(db,r -> new ClientStatus(user.user(),r.getString(1),r.getString(2),r.getString(3),r.getLong(4)),
                "SELECT version,platform,state,seen FROM client_status WHERE project=? AND account=?",project,user.user());
            if (old!=null && now()-old.seen()<5) return null;
            update(db,"INSERT INTO client_status VALUES(?,?,?,?,?,?) ON CONFLICT(project,account) DO UPDATE SET " +
                "version=excluded.version,platform=excluded.platform,state=excluded.state,seen=excluded.seen",
                project,user.user(),version,platform,state,now());
            if (old==null || !old.version().equals(version) || !old.state().equals(state))
                audit(db,project,user.user(),"client_status",platform+" "+version+" "+state);
            return null;
        });
    }

    void delete(String project,Security.Identity user) throws Exception {
        store.write(db -> {
            lockProject(db,project);
            String role=one(db,r -> r.getString(1),"SELECT role FROM team_member WHERE project=? AND account=?",project,user.user());
            if (!"owner".equals(role)) throw new Problem(403,"Doar proprietarul poate șterge proiectul.");
            update(db,"INSERT INTO deleted_project VALUES(?,?)",project,now());
            update(db,"DELETE FROM revision_file WHERE revision IN (SELECT id FROM revision WHERE project=?)",project);
            for (String table : List.of("merge_proposal","client_status","file_lock","nick_invite","invitation","fragment","ai_merge","file","object","revision","audit","team_member","team_project"))
                update(db,"DELETE FROM "+table+" WHERE project=?",project);
            return null;
        });
    }

    void leave(String project, Security.Identity user) throws Exception {
        store.write(db -> {
            lockProject(db, project);
            String role = one(db, r -> r.getString(1),
                "SELECT role FROM team_member WHERE project=? AND account=?", project, user.user());
            if (role == null) throw new Problem(404, "Proiect indisponibil.");
            if (role.equals("owner")) throw new Problem(409, "Proprietarul poate deconecta directorul local.");
            update(db, "DELETE FROM file_lock WHERE project=? AND actor=?", project, user.user());
            update(db, "DELETE FROM client_status WHERE project=? AND account=?", project, user.user());
            update(db, "DELETE FROM team_member WHERE project=? AND account=?", project, user.user());
            update(db, "DELETE FROM nick_invite WHERE project=? AND recipient=?", project, user.user());
            audit(db, project, user.user(), "left", "");
            return null;
        });
    }

    String inviteLink(String project, Security.Identity user,String role) throws Exception {
        role=inviteRole(role);
        String code=Security.random(24);
        String permission=role;
        return store.write(db -> {
            lockProject(db,project);
            requireManager(db,project,user);
            update(db,"DELETE FROM invitation WHERE expires<=?",now());
            update(db,"INSERT INTO invitation(token,project,expires,role) VALUES (?,?,?,?)",
                Security.hash(code),project,now()+7*86400,permission);
            audit(db,project,user.user(),"invite_link",permission);
            return code;
        });
    }

    void inviteNickname(String project,Security.Identity user,String recipient,String requestedRole) throws Exception {
        String nickname=recipient.strip().toLowerCase(Locale.ROOT);
        String role=inviteRole(requestedRole);
        if (!Security.USER.matcher(nickname).matches()) throw new Problem(400,"Introdu numele de utilizator al colegului.");
        store.write(db -> {
            lockProject(db,project);
            requireManager(db,project,user);
            if (one(db,r -> true,"SELECT 1 FROM account WHERE name=?",nickname)==null)
                throw new Problem(404,"Contul nu a fost găsit.");
            if (one(db,r -> true,"SELECT 1 FROM team_member WHERE account=? AND project=?",nickname,project)!=null)
                throw new Problem(409,"Acest coleg este deja membru.");
            update(db,"INSERT INTO nick_invite VALUES (?,?,?,?,?,?) ON CONFLICT(project,recipient) DO UPDATE SET "
                +"sender=excluded.sender,role=excluded.role,expires=excluded.expires",
                Security.random(18),project,user.user(),nickname,role,now()+7*86400);
            audit(db,project,user.user(),"invite_nickname",nickname);
            return null;
        });
    }

    List<Invitation> inbox(Security.Identity person) throws Exception {
        return store.read(db -> all(db,r -> new Invitation(r.getString(1),r.getString(2),r.getString(3),
            r.getString(4),r.getLong(5)),
            "SELECT i.id,p.name,i.sender,i.role,i.expires FROM nick_invite i JOIN team_project p USING(project) "
                +"WHERE recipient=? AND expires>? ORDER BY expires DESC",person.user(),now()));
    }

    String answerInvite(Security.Identity person,String id,boolean accept) throws Exception {
        return store.write(db -> {
            String target=one(db,r -> r.getString(1),"SELECT project FROM nick_invite WHERE id=? AND recipient=?",id,person.user());
            if (target==null) throw new Problem(404,"Invitația nu mai este disponibilă.");
            lockProject(db,target);
            String[] invite=one(db,r -> new String[]{r.getString(1),r.getString(2)},
                "DELETE FROM nick_invite WHERE id=? AND recipient=? AND expires>? RETURNING project,role",
                id,person.user(),now());
            if (invite==null) throw new Problem(404,"Invitația nu mai este disponibilă.");
            if (accept) addMember(db,person,invite[0],invite[1]);
            else audit(db,invite[0],person.user(),"invite_declined","");
            return invite[0];
        });
    }

    String useLink(Security.Identity person,String code) throws Exception {
        if (!Security.TOKEN.matcher(code).matches()) throw new Problem(404,"Invitația este invalidă sau a expirat.");
        return store.write(db -> {
            String token=Security.hash(code);
            String target=one(db,r -> r.getString(1),"SELECT project FROM invitation WHERE token=?",token);
            if (target==null) throw new Problem(404,"Invitația este invalidă sau a expirat.");
            lockProject(db,target);
            String[] invite=one(db,r -> new String[]{r.getString(1),r.getString(2)},
                "SELECT project,role FROM invitation WHERE token=? AND expires>? FOR UPDATE",token,now());
            if (invite==null) throw new Problem(404,"Invitația este invalidă sau a expirat.");
            if (addMember(db,person,invite[0],invite[1])) update(db,"DELETE FROM invitation WHERE token=?",token);
            return invite[0];
        });
    }

    private static String inviteRole(String role) {
        if (!Set.of("editor","reader").contains(role)) throw new Problem(400,"Rol indisponibil.");
        return role;
    }
    private static boolean addMember(Connection db,Security.Identity person,String project,String role) throws SQLException {
        lockProject(db,project);
        int added=update(db,"INSERT INTO team_member VALUES (?,?,?) ON CONFLICT DO NOTHING",project,person.user(),role);
        if (added==0) return false;
        audit(db,project,person.user(),"joined",role);
        return true;
    }

    static Manifest snapshot(Connection db,String project) throws SQLException {
        if (one(db,r -> true,"SELECT 1 FROM deleted_project WHERE project=?",project)!=null)
            throw new Problem(404,"Proiectul a fost șters.");
        long revision=one(db,r -> r.getLong(1),"SELECT COALESCE(MAX(id),0) FROM revision WHERE project=?",project);
        Map<String,String> files=new LinkedHashMap<>();
        for (var item : all(db,r -> Map.entry(r.getString(1),r.getString(2)),
            "SELECT path,sha FROM file WHERE project=? ORDER BY path",project)) files.put(item.getKey(),item.getValue());
        return new Manifest(revision,files);
    }
    Manifest snapshot(String project) throws Exception { return store.read(db -> snapshot(db,project)); }
    List<History> history(String project) throws Exception {
        return store.read(db -> all(db,r -> new History(r.getLong(1),r.getLong(2),r.getString(3),r.getInt(4)),
            "SELECT id,date,author,changes FROM revision WHERE project=? ORDER BY id DESC LIMIT 60",project));
    }
    List<Event> auditTrail(String project) throws Exception {
        return store.read(db -> all(db,r -> new Event(r.getString(1),r.getString(2),r.getString(3),r.getLong(4)),
            "SELECT actor,kind,detail,date FROM audit WHERE project=? ORDER BY id DESC LIMIT 100",project));
    }

    byte[] download(String project,String sha) throws Exception {
        byte[] data=store.read(db -> one(db,r -> r.getBytes(1),"SELECT data FROM object WHERE project=? AND sha=?",project,sha));
        if (data==null) throw new Problem(404,"Conținut indisponibil.");
        return data;
    }
    void upload(String project,Security.Identity user,String sha,byte[] bytes) throws Exception {
        if (!Security.hash(bytes).equals(sha)) throw new Problem(400,"Amprenta conținutului nu corespunde.");
        store.write(db -> {
            lockProject(db,project);
            requireEditor(db,project,user);
            if (one(db,r -> true,"SELECT 1 FROM object WHERE project=? AND sha=?",project,sha)==null) {
                long size=one(db,r -> r.getLong(1),"SELECT COALESCE(SUM(octet_length(data)),0) FROM object WHERE project=?",project);
                if (size+bytes.length>QUOTA) throw new Problem(413,"Spațiul proiectului este plin.");
                update(db,"INSERT INTO object VALUES (?,?,?)",project,sha,bytes);
            }
            return null;
        });
    }

    long commit(String project,Security.Identity user,long expected,Map<String,String> edits,boolean editing) throws Exception {
        return store.write(db -> commitLocked(db,project,user,expected,edits,editing));
    }

    private long commitLocked(Connection db,String project,Security.Identity user,long expected,Map<String,String> edits,boolean editing) throws Exception {
        if (edits.size()>3000) throw new Problem(413,"Prea multe fișiere.");
            lockProject(db,project);
            requireEditor(db,project,user);
            Manifest manifest=snapshot(db,project);
            if (manifest.revision()!=expected) throw new Problem(409,"Proiectul s-a schimbat pe server. Se va reîncerca.");
            Map<String,String> changes=new LinkedHashMap<>();
            Map<String,String> result=new LinkedHashMap<>(manifest.files());
            for (var entry : edits.entrySet()) {
                String path=filePath(entry.getKey()), sha=entry.getValue();
                if (sha!=null && !HASH.matcher(sha).matches()) throw new Problem(400,"Amprentă invalidă.");
                if (Objects.equals(result.get(path),sha)) continue;
                EditLock hold=activeLock(db,project,path);
                if (hold!=null && !hold.owner().equals(user.user())) throw new Problem(423,"Fișier blocat de "+hold.owner()+".");
                if (sha==null) result.remove(path);
                else {
                    if (one(db,r -> true,"SELECT 1 FROM object WHERE project=? AND sha=?",project,sha)==null)
                        throw new Problem(400,"Conținut indisponibil.");
                    result.put(path,sha);
                }
                changes.put(path,sha);
            }
            validatePaths(result.keySet());
            if (changes.isEmpty()) return manifest.revision();
            long revision=one(db,r -> r.getLong(1),
                "INSERT INTO revision(project,author,date,changes) VALUES (?,?,?,?) RETURNING id",project,user.user(),now(),changes.size());
            for (var edit : changes.entrySet()) {
                String path=edit.getKey(), next=edit.getValue();
                if (next==null) {
                    update(db,"DELETE FROM file WHERE project=? AND path=?",project,path);
                    update(db,"DELETE FROM file_lock WHERE project=? AND path=?",project,path);
                } else {
                    update(db,"INSERT INTO file VALUES (?,?,?) ON CONFLICT(project,path) DO UPDATE SET sha=excluded.sha",project,path,next);
                    if (editing && manifest.files().containsKey(path)) renewAtSave(db,project,path,user.user());
                }
                update(db,"INSERT INTO revision_file VALUES (?,?,?,?)",revision,path,manifest.files().get(path),next);
                documents.index(db,project,path,next);
            }
            audit(db,project,user.user(),"publish","#"+revision+" · "+changes.size());
            return revision;
    }

    private static void validatePaths(Set<String> paths) {
        if (paths.size()>3000) throw new Problem(413,"Maximum 3000 de fișiere.");
        Set<String> folded=new LinkedHashSet<>();
        for (var path : paths) if (!folded.add(path.toLowerCase(Locale.ROOT)))
            throw new Problem(409,"Două fișiere au aceeași cale.");
        for (String path : folded) {
            while (path.contains("/")) {
                path=path.substring(0,path.lastIndexOf('/'));
                if (folded.contains(path)) throw new Problem(409,"Un fișier și un director au aceeași cale.");
            }
        }
    }

    private static EditLock activeLock(Connection db,String project,String path) throws SQLException {
        return one(db,r -> new EditLock(path,r.getString(1),r.getLong(2),r.getString(3)),
            "SELECT actor,expires,kind FROM file_lock WHERE project=? AND path=? AND expires>?",project,path,now());
    }
    List<EditLock> locks(String project) throws Exception {
        return store.read(db -> all(db,r -> new EditLock(r.getString(1),r.getString(2),r.getLong(3),r.getString(4)),
            "SELECT path,actor,expires,kind FROM file_lock WHERE project=? AND expires>? ORDER BY path",project,now()));
    }

    private static void hold(Connection db,String project,String path,String actor,long expires,String kind) throws SQLException {
        update(db,"INSERT INTO file_lock(project,path,actor,expires,kind) VALUES (?,?,?,?,?) "
            +"ON CONFLICT(project,path) DO UPDATE SET actor=excluded.actor,expires=excluded.expires,kind=excluded.kind",
            project,path,actor,expires,kind);
    }

    private static void renewAtSave(Connection db,String project,String path,String actor) throws SQLException {
        EditLock previous=activeLock(db,project,path);
        if (previous!=null && previous.kind().equals("manual")) return;
        String kind=previous!=null && previous.kind().equals("edit") ? "edit" : "autosave";
        hold(db,project,path,actor,now()+(kind.equals("edit")?EDIT_SECONDS:SAVE_SECONDS),kind);
        if (previous==null) audit(db,project,actor,"edit_autosave",path);
    }

    private static void requireAvailable(EditLock active,Security.Identity user) {
        if (active!=null && !active.owner().equals(user.user()))
            throw new Problem(423,"Fișier blocat de "+active.owner()+".");
    }

    EditLock startEdit(String project,Security.Identity user,String path,String expected) throws Exception {
        filePath(path);
        if (!HASH.matcher(expected).matches()) throw new Problem(400,"Lipsește amprenta versiunii locale.");
        return store.write(db -> {
            lockProject(db,project);
            requireEditor(db,project,user);
            var active=activeLock(db,project,path);
            requireAvailable(active,user);
            String sha=one(db,r -> r.getString(1),"SELECT sha FROM file WHERE project=? AND path=?",project,path);
            if (sha==null) throw new Problem(404,"Fișierul nu se află pe server.");
            if (!expected.equals(sha)) throw new Problem(409,"Fișierul s-a schimbat pe server. Deschide-l după sincronizare.");
            if (active!=null && active.kind().equals("manual")) return active;
            long expire=now()+EDIT_SECONDS;
            hold(db,project,path,user.user(),expire,"edit");
            if (active==null || !active.kind().equals("edit")) audit(db,project,user.user(),"edit_start",path);
            return new EditLock(path,user.user(),expire,"edit");
        });
    }

    void requireEditableFile(String project,Security.Identity user,String path) throws Exception {
        store.read(db -> {
            requireEditor(db,project,user);
            requireAvailable(activeLock(db,project,path),user);
            return null;
        });
    }

    void lock(String project,Security.Identity user,String path,boolean release,boolean canForce) throws Exception {
        filePath(path);
        store.write(db -> {
            lockProject(db,project);
            requireEditor(db,project,user);
            EditLock active=activeLock(db,project,path);
            if (!(release && canForce && user.roles().get(project).equals("owner"))) requireAvailable(active,user);
            if (release) update(db,"DELETE FROM file_lock WHERE project=? AND path=?",project,path);
            else {
                if (one(db,r -> true,"SELECT 1 FROM file WHERE project=? AND path=?",project,path)==null)
                    throw new Problem(404,"Fișierul nu se află încă pe server.");
                hold(db,project,path,user.user(),now()+1200,"manual");
            }
            audit(db,project,user.user(),release?"unlock":"lock",path);
            return null;
        });
    }
}
