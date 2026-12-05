package smartsync

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64
import java.util.HexFormat
import kotlinx.serialization.json.*

internal const val DEFAULT_ENDPOINT = "http://127.0.0.1:18796"
internal const val APP_VERSION = "2.0.1"
private const val MAX_FILE = 16 * 1024 * 1024
private val serverId = Regex("[a-z0-9][a-z0-9_-]{0,47}")
private val objectHash = Regex("[0-9a-f]{64}")
private val httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
    .version(HttpClient.Version.HTTP_1_1).build()

internal data class TeamProject(val id: String, val name: String, val editable: Boolean, val owner: Boolean = false,
    val admin: Boolean = false) {
    val manages get() = owner || admin
    val roleName get() = when {
        owner -> "owner"
        admin -> "admin"
        editable -> "editor"
        else -> "reader"
    }
}
internal data class FileDelivery(val code: String, val name: String, val bytes: Long, val expires: Long, val link: String) {
    val formattedCode: String get() = code.chunked(4).joinToString("-")
}
internal data class TeamInvitation(val id: String, val project: String, val sender: String, val role: String)
internal data class TeamLock(val path: String, val owner: String, val expires: Long, val kind: String = "manual")
internal data class TeamMember(val user: String, val role: String, val version: String, val platform: String, val state: String, val seen: Long)
internal data class AppliedMerge(val path: String, val local: String, val remote: String, val result: String)
internal data class TeamState(val manifest: TeamManifest, val revisions: List<TeamRevision>, val locks: List<TeamLock>, val approvals: List<AppliedMerge> = emptyList())
internal data class MergeProposal(val id: String, val path: String, val base: String, val local: String, val remote: String,
    val result: String?, val content: String?, val explanation: String, val localAuthor: String, val remoteAuthor: String,
    val status: String, val canDecide: Boolean)
internal data class ClientStatus(val user: String, val version: String, val platform: String, val state: String, val seen: Long)
internal data class TeamActivity(val date: Long, val user: String, val action: String, val detail: String)
internal data class ProjectAnswer(val text: String, val sources: List<String>)
internal data class TeamRevision(val id: Long, val time: Long, val author: String, val count: Int)
internal data class TeamManifest(val revision: Long, val files: Map<String, String>)
internal data class TeamConflict(val path: String, val base: String?, val local: String?, val remote: String?)
internal data class SyncView(
    val manifest: TeamManifest,
    val outgoing: Map<String, String?>,
    val incoming: Map<String, String?>,
    val conflicts: List<TeamConflict>,
    val revisions: List<TeamRevision>,
    val locks: List<TeamLock> = emptyList(),
    val blockedPaths: Map<String, String> = emptyMap(),
    val approvals: List<AppliedMerge> = emptyList()
)

internal class TeamRequestException(val status: Int, message: String) : RuntimeException(message)

internal class TeamServer(endpoint: String, private val token: String?) {
    private val uri = URI(endpoint.trim().trimEnd('/'))
    val endpoint = uri.toString()
    val member = token?.substringBefore(':').orEmpty()
    val accountIdentity = "$endpoint|$member"
    init {
        require(uri.host != null && uri.userInfo == null && uri.query == null && uri.fragment == null &&
            (uri.scheme == "https" || (uri.scheme == "http" && uri.host in setOf("localhost", "127.0.0.1")))) {
            "Alege o adresă HTTPS pentru server."
        }
        require(token == null || (serverId.matches(member) && token.substringAfter(':', "").matches(Regex("[A-Za-z0-9_-]{32,128}")))) {
            "Codul de acces trebuie să conțină numele și cheia, separate prin două puncte."
        }
    }

    private data class ProjectListing(val projects: List<TeamProject>, val checkedAt: Long)
    private val membershipLock = Any()
    private var membership: ProjectListing? = null

    fun projects(): List<TeamProject> = projectListing(maxAgeMillis = 0)

    // A single recent listing is sufficient for all mounted projects in this session.
    internal fun projectAccess(projectId: String, forceRefresh: Boolean = false): TeamProject? =
        projectListing(maxAgeMillis = if (forceRefresh) 0 else 1_200).firstOrNull { it.id == projectId }

    private fun projectListing(maxAgeMillis: Long): List<TeamProject> = synchronized(membershipLock) {
        val cached = membership
        if (cached != null && System.nanoTime() - cached.checkedAt < maxAgeMillis * 1_000_000) {
            return@synchronized cached.projects
        }
        val available = text("/projects", timeout = 8).lineSequence().filter(String::isNotBlank).map {
            val (id, name, role) = it.split('\t')
            require(serverId.matches(id) && role in setOf("reader", "editor", "owner", "admin"))
            TeamProject(id, decode(name), role != "reader", role == "owner", role == "admin")
        }.toList()
        membership = ProjectListing(available, System.nanoTime())
        available
    }

    companion object {
        fun authenticate(endpoint: String, username: String, password: String, register: Boolean, otp: String = ""): TeamServer {
            require(username.isNotBlank() && '\n' !in username && password.isNotBlank())
            val public = TeamServer(endpoint, null)
            val route = if (register) "/auth/register" else "/auth/login"
            val token = public.command(route, "username" to username.trim(), "password" to password, "otp" to otp.trim())
            return TeamServer(endpoint, token)
        }
    }

    fun saveSession(file: Path) {
        Files.createDirectories(file.parent)
        val permissions = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        val temp = if (Files.getFileStore(file.parent).supportsFileAttributeView("posix"))
            Files.createTempFile(file.parent, ".session-", ".tmp", permissions)
        else Files.createTempFile(file.parent, ".session-", ".tmp")
        try {
            Files.writeString(temp, endpoint + "\n" + requireNotNull(token) + "\n")
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    fun logout() { command("/auth/logout") }
    private fun proposal(json: JsonObject) = MergeProposal(
        json.getValue("id").jsonPrimitive.content, json.getValue("path").jsonPrimitive.content,
        json.getValue("base").jsonPrimitive.content, json.getValue("local").jsonPrimitive.content,
        json.getValue("remote").jsonPrimitive.content, json["result"]?.jsonPrimitive?.contentOrNull,
        json["content"]?.jsonPrimitive?.contentOrNull, json.getValue("explanation").jsonPrimitive.content,
        json.getValue("localAuthor").jsonPrimitive.content, json.getValue("remoteAuthor").jsonPrimitive.content,
        json.getValue("status").jsonPrimitive.content, json.getValue("canDecide").jsonPrimitive.boolean)

    fun members(project: TeamProject): List<TeamMember> =
        Json.parseToJsonElement(text(route(project,"members"))).jsonArray.map { value ->
            val j=value.jsonObject
            TeamMember(j.getValue("user").jsonPrimitive.content,j.getValue("role").jsonPrimitive.content,
                j.getValue("version").jsonPrimitive.content,j.getValue("platform").jsonPrimitive.content,
                j.getValue("state").jsonPrimitive.content,j.getValue("seen").jsonPrimitive.long)
        }

    fun changeMember(project: TeamProject, user: String, role: String) {
        command(route(project,"member"),"user" to user,"role" to role)
    }

    fun proposals(project: TeamProject): List<MergeProposal> =
        Json.parseToJsonElement(text(route(project,"proposals"))).jsonArray.map { proposal(it.jsonObject) }

    fun propose(project: TeamProject, conflict: TeamConflict): MergeProposal {
        val payload=buildJsonObject {
            put("path",conflict.path); put("base",requireNotNull(conflict.base))
            put("local",requireNotNull(conflict.local)); put("remote",requireNotNull(conflict.remote))
        }
        return proposal(Json.parseToJsonElement(jsonRequest(route(project,"propose"),payload,timeout=85).decodeToString()).jsonObject)
    }

    fun decideProposal(project: TeamProject, id: String, accept: Boolean): Long {
        val payload=buildJsonObject { put("id",id); put("accept",accept) }
        return jsonRequest(route(project,"decide"),payload).decodeToString().toLong()
    }

    fun state(project: TeamProject): TeamState {
        val json=try {
            Json.parseToJsonElement(text(route(project,"state"))).jsonObject
        } catch(e: TeamRequestException) {
            if(e.status!=404) throw e
            return TeamState(manifest(project),history(project),locks(project))
        }
        val head=json.getValue("manifest").jsonObject
        return TeamState(TeamManifest(head.getValue("revision").jsonPrimitive.long,
            head.getValue("files").jsonObject.mapValues { it.value.jsonPrimitive.content }),
            json.getValue("history").jsonArray.map { v ->
                val j=v.jsonObject
                TeamRevision(j.getValue("id").jsonPrimitive.long,j.getValue("date").jsonPrimitive.long,
                    j.getValue("author").jsonPrimitive.content,j.getValue("count").jsonPrimitive.int)
            },
            json.getValue("locks").jsonArray.map { v ->
                val j=v.jsonObject
                TeamLock(j.getValue("path").jsonPrimitive.content,j.getValue("owner").jsonPrimitive.content,
                    j.getValue("expires").jsonPrimitive.long,j.getValue("kind").jsonPrimitive.content)
            },
            json["approvals"]?.jsonArray.orEmpty().map { v ->
                val j=v.jsonObject
                AppliedMerge(j.getValue("path").jsonPrimitive.content,j.getValue("local").jsonPrimitive.content,
                    j.getValue("remote").jsonPrimitive.content,j.getValue("result").jsonPrimitive.content)
            })
    }

    fun clients(project: TeamProject): List<ClientStatus> =
        text(route(project, "clients")).lineSequence().filter(String::isNotBlank).map {
            val f = it.split('\t')
            ClientStatus(f[0], f[1], f[2], f[3], f[4].toLong())
        }.toList()

    fun reportStatus(project: TeamProject, state: String) {
        val os = System.getProperty("os.name")
        val platform = when {
            os.startsWith("Windows") -> "Windows"
            os.startsWith("Mac") -> "macOS"
            os.startsWith("Linux") -> "Linux"
            else -> "Other"
        }
        command(route(project, "status"), "version" to APP_VERSION, "platform" to platform, "state" to state, timeout = 8)
    }

    fun deleteProject(project: TeamProject) { command(route(project, "delete")) }
    fun leaveProject(project: TeamProject) { command(route(project, "leave")) }
    fun createProject(name: String): String = command("/projects/create", "name" to name)
    fun joinProject(code: String): String =
        command("/projects/join", "code" to requireNotNull(inviteCode(code, this.endpoint)) { "Invitație invalidă." })

    fun invite(project: TeamProject, role: String = "editor"): String = command(route(project, "invite"), "role" to role)
    fun inviteLink(project: TeamProject, role: String): String =
        endpoint.removeSuffix("/api") + "/invite/" + invite(project, role)
    fun inviteNickname(project: TeamProject, nickname: String, role: String) {
        command(route(project, "invitenick"), "nickname" to nickname.trim(), "role" to role)
    }
    fun inbox(): List<TeamInvitation> =
        text("/invitations").lineSequence().filter(String::isNotBlank).map {
            val (id, name, sender, role) = it.split('\t')
            TeamInvitation(id, decode(name), sender, role)
        }.toList()
    fun answerInvite(item: TeamInvitation, accept: Boolean): String =
        command(if (accept) "/invitations/accept" else "/invitations/decline", "id" to item.id)

    fun deliveryPortal(): URI = URI(endpoint.removeSuffix("/api") + "/share/")

    fun deliver(file: Path, pdf: Boolean): FileDelivery {
        require(Files.isRegularFile(file)) { "Alege un fișier." }
        val size = Files.size(file)
        require(size <= (if (pdf) 8 * 1024 * 1024 else MAX_FILE)) {
            if (pdf) "Conversia acceptă fișiere DOCX de cel mult 8 MiB."
            else "Fișierul depășește limita de 16 MiB."
        }
        val filename = Base64.getUrlEncoder().encodeToString(file.fileName.toString().encodeToByteArray())
        val response = request("/deliveries", "POST", HttpRequest.BodyPublishers.ofFile(file), timeout = 75,
            additionalHeaders = mapOf("Content-Type" to "application/octet-stream",
                "X-SmartSync-Name" to filename, "X-SmartSync-Format" to if (pdf) "pdf" else "original"))
        val receipt = Json.parseToJsonElement(response.decodeToString()).jsonObject
        val code = receipt.getValue("code").jsonPrimitive.content
        require(Regex("[2-9A-HJ-NP-Z]{16}").matches(code)) { "Codul primit nu este valid." }
        return FileDelivery(code, receipt.getValue("name").jsonPrimitive.content,
            receipt.getValue("bytes").jsonPrimitive.long, receipt.getValue("expires").jsonPrimitive.long,
            deliveryPortal().resolve(code).toString())
    }

    fun revokeDelivery(code: String) { command("/deliveries/revoke", "code" to code) }

    fun otpEnabled(): Boolean = text("/auth/totp") == "on"
    fun prepareOtp(): String = command("/auth/totp/start")
    fun confirmOtp(code: String): List<String> = command("/auth/totp/confirm", "code" to code.trim()).lines()
    fun disableOtp(code: String) { command("/auth/totp/disable", "code" to code.trim()) }

    fun locks(project: TeamProject, timeout: Long = 45): List<TeamLock> =
        text(route(project, "locks"), timeout = timeout).lineSequence().filter(String::isNotBlank).map {
            val fields = it.split('\t')
            val (path, owner, expires) = fields
            TeamLock(decode(path), owner, expires.toLong(), fields.getOrElse(3) { "manual" })
        }.toList()
    fun setLock(project: TeamProject, path: String, release: Boolean) {
        command(route(project, if (release) "unlock" else "lock"), "path" to path)
    }
    fun finishEdit(project: TeamProject, path: String) {
        command(route(project, "finish"), "path" to path)
    }
    fun startEdit(project: TeamProject, file: String, expected: String): TeamLock {
        val input = buildJsonObject { put("path", file); put("sha", expected) }
        val hold = Json.parseToJsonElement(jsonRequest(route(project, "edit"), input).decodeToString()).jsonObject
        return TeamLock(hold.getValue("path").jsonPrimitive.content, hold.getValue("owner").jsonPrimitive.content,
            hold.getValue("expires").jsonPrimitive.long, hold.getValue("kind").jsonPrimitive.content)
    }

    fun suggestCorrection(project: TeamProject, source: RepairSource, instruction: String): RepairSuggestion {
        val input = buildJsonObject {
            put("path", source.path)
            put("sha", source.sha)
            put("content", source.text)
            put("instruction", instruction.trim())
        }
        val result = Json.parseToJsonElement(jsonRequest(route(project, "repair"), input, timeout = 55).decodeToString()).jsonObject
        val status = result.getValue("status").jsonPrimitive.content
        val content = result.getValue("content").jsonPrimitive.content.takeIf { status == "fixed" }
        return RepairSuggestion(content, result.getValue("explanation").jsonPrimitive.content)
    }

    fun audit(project: TeamProject): List<TeamActivity> =
        text(route(project, "audit")).lineSequence().filter(String::isNotBlank).map {
            val (date, user, action, detail) = it.split('\t')
            TeamActivity(date.toLong(), user, action, decode(detail))
        }.toList()

    fun askProject(project: TeamProject, question: String): ProjectAnswer {
        val input = buildJsonObject { put("question", question) }
        val raw = jsonRequest(route(project, "ask"), input, 60, acceptJson = true).decodeToString()
        val output = Json.parseToJsonElement(raw).jsonObject
        return ProjectAnswer(output.getValue("text").jsonPrimitive.content,
            output.getValue("sources").jsonArray.map { it.jsonPrimitive.content })
    }
    fun pdf(project: TeamProject, path: String): ByteArray =
        jsonRequest(route(project, "pdf"), buildJsonObject { put("path", path) }, 65, maximum = MAX_FILE)

    fun proposeMerge(project: TeamProject, conflict: TeamConflict): String? {
        val result = command(route(project, "merge"), "path" to conflict.path, "base" to (conflict.base ?: return null),
            "local" to (conflict.local ?: return null), "remote" to (conflict.remote ?: return null), timeout = 85)
        return when {
            result == "review" -> null
            result.startsWith("merged\n") -> result.removePrefix("merged\n")
            else -> error("Rezultatul combinării nu este valid.")
        }
    }

    fun conflictExplanation(project: TeamProject, conflict: TeamConflict): String =
        command(route(project,"conflictinfo"), "path" to conflict.path, "base" to conflict.base.orEmpty(),
            "local" to conflict.local.orEmpty(), "remote" to conflict.remote.orEmpty())

    fun manifest(project: TeamProject): TeamManifest {
        val lines = text(route(project, "manifest")).lineSequence().toList()
        return TeamManifest(lines.first().toLong(), lines.drop(1).filter(String::isNotBlank).associate {
            val (path, sha) = it.split('\t')
            require(objectHash.matches(sha))
            val relative = decode(path)
            requireTeamPath(relative)
            relative to sha
        })
    }

    fun history(project: TeamProject): List<TeamRevision> =
        text(route(project, "history")).lineSequence().filter(String::isNotBlank).map {
            val (id, time, author, count) = it.split('\t')
            TeamRevision(id.toLong(), time.toLong(), author, count.toInt())
        }.toList()

    fun download(project: TeamProject, sha: String): ByteArray {
        require(objectHash.matches(sha))
        val data = request(route(project, "blob/$sha"), maximum = MAX_FILE)
        check(hash(data) == sha) { "Amprenta fișierului primit nu corespunde." }
        return data
    }

    fun upload(project: TeamProject, sha: String, file: Path) {
        check(Files.size(file) <= MAX_FILE) { "Un fișier depășește limita de 16 MiB." }
        request(route(project, "blob/$sha"), "PUT", HttpRequest.BodyPublishers.ofFile(file))
    }

    fun publish(project: TeamProject, revision: Long, files: Map<String, String?>, editing: Boolean = false): Long {
        val payload = buildJsonObject {
            put("revision", revision)
            if (editing) put("editing", true)
            putJsonObject("files") { files.forEach { (path, value) -> put(path, value) } }
        }
        return jsonRequest(route(project, "commit"), payload).decodeToString().toLong()
    }

    private fun command(path: String, vararg fields: Pair<String, String>, timeout: Long = 45): String =
        jsonRequest(path, buildJsonObject { fields.forEach { (key, value) -> put(key, value) } }, timeout).decodeToString()

    private fun jsonRequest(path: String, json: JsonObject, timeout: Long = 45,
        maximum: Int = 5 * 1024 * 1024, acceptJson: Boolean = false): ByteArray =
        request(path, "POST", HttpRequest.BodyPublishers.ofString(json.toString()), timeout, maximum,
            json = true, acceptJson = acceptJson)

    private fun route(project: TeamProject, action: String) = "/p/${project.id}/$action"

    private fun text(path: String, body: String? = null, timeout: Long = 45): String =
        if (body == null) request(path, timeout = timeout).decodeToString()
        else request(path, "POST", HttpRequest.BodyPublishers.ofString(body), timeout = timeout).decodeToString()

    private fun request(path: String, method: String = "GET", body: HttpRequest.BodyPublisher = HttpRequest.BodyPublishers.noBody(),
        timeout: Long = 45, maximum: Int = 5 * 1024 * 1024, json: Boolean = false,
        acceptJson: Boolean = false, additionalHeaders: Map<String, String> = emptyMap()): ByteArray {
        val builder = HttpRequest.newBuilder(URI(endpoint + path)).header("X-SmartSync-Protocol", "2")
        if (json) builder.header("Content-Type", "application/json")
        if (acceptJson) builder.header("Accept", "application/json")
        additionalHeaders.forEach { (name, value) -> builder.header(name, value) }
        if (token != null) builder.header("Authorization", "Bearer $token")
        val req = builder.timeout(Duration.ofSeconds(timeout)).method(method, body).build()
        val response = httpClient.send(req, HttpResponse.BodyHandlers.ofInputStream())
        response.body().use { stream ->
            if (response.statusCode() !in 200..299) {
                val message = stream.readNBytes(512).decodeToString().trim()
                val status = response.statusCode()
                val messageToShow = message.takeUnless { it.isBlank() || '<' in it }
                    ?: "Server indisponibil (HTTP $status)."
                throw TeamRequestException(status, messageToShow)
            }
            val bytes = stream.readNBytes(maximum + 1)
            check(bytes.size <= maximum) { "Răspunsul serverului depășește limita." }
            return bytes
        }
    }
}

internal enum class SyncAction { CHECK, PUBLISH, DOWNLOAD }
internal enum class ConflictChoice { LOCAL, SERVER, MERGED }

internal class TeamSync(private val workspace: Workspace, private val server: TeamServer, private val project: TeamProject,
    private val protection: LocalEditProtection? = null) {
    private val peer = "${server.endpoint}|${project.id}"
    private fun local(state: WorkspaceState) = state.files.associate { it.path to it.sha }

    fun view(state: WorkspaceState): SyncView {
        val snapshot = server.state(project)
        val remote = snapshot.manifest
        val base = workspace.syncBase(state.root, peer)
        val received = workspace.remoteEditContexts(state.root, peer)
        val local = local(state)
        val outgoing = linkedMapOf<String, String?>()
        val incoming = linkedMapOf<String, String?>()
        val common = linkedMapOf<String, String?>()
        val conflicts = mutableListOf<TeamConflict>()
        for (path in (local.keys + remote.files.keys + base.keys).sorted()) {
            val current = local[path]
            val shared = remote.files[path]
            val last = base[path]
            when {
                current == shared -> if (last != current && state.pending.none { it.path == path }) common[path] = current
                shared == last && received[path]?.received == last && received.containsKey(path) ->
                    conflicts += TeamConflict(path, received.getValue(path).base, current, shared)
                shared == last -> outgoing[path] = current
                current == last -> incoming[path] = shared
                else -> conflicts += TeamConflict(path, last, current, shared)
            }
        }
        if (common.isNotEmpty()) workspace.saveSyncBase(state.root, peer, common)
        return SyncView(remote, outgoing, incoming, conflicts, snapshot.revisions, snapshot.locks, approvals = snapshot.approvals)
    }

    fun openForEdit(root: Path, file: Entry): TeamLock? {
        val path = workspace.workingFile(root, file.path)
        require(Files.isRegularFile(path)) { "Fișierul nu mai există în director." }
        val common = workspace.syncBase(root, peer)[file.path]
        val remote = common ?: server.manifest(project).files[file.path] ?: return null
        return server.startEdit(project, file.path, common ?: file.sha.also {
            check(it == remote) { "Fișierul s-a schimbat pe server. Deschide-l după sincronizare." }
        }).also { workspace.clearRemoteEdit(root, peer, setOf(file.path)) }
    }

    fun finishFileEdit(root: Path, path: String): WorkspaceState {
        val local = workspace.inspect(root)
        val fresh = view(local)
        val hold = fresh.locks.firstOrNull { it.path == path }
        require(hold == null || hold.owner == server.member) { "Fișierul este rezervat de un coleg." }
        if (path in fresh.outgoing && local.pending.none { it.path == path }) {
            val candidate = mapOf(path to fresh.outgoing[path])
            val blocked = mutableMapOf<String, String>()
            val allowed = safeUploads(local, fresh.manifest.files.keys, candidate, blocked)
            publish(local, fresh.manifest.revision, allowed, editing = false)
        }
        server.finishEdit(project, path)
        return workspace.inspect(root)
    }

    fun transfer(state: WorkspaceState, action: SyncAction, automatic: Boolean = false,
        reviewedRevision: Long? = null, editing: Boolean = false): SyncView {
        val view = view(state)
        if (action == SyncAction.CHECK) return view
        require(automatic || state.pending.isEmpty()) { "Aprobă întâi modificările locale în panoul Modificări." }
        require(automatic || view.conflicts.isEmpty()) { "Rezolvă conflictele afișate înainte de sincronizare." }
        val blocked = linkedMapOf<String, String>()
        when (action) {
            SyncAction.PUBLISH -> {
                require(project.editable) { "Acces doar pentru citire." }
                val held = view.locks.filter { it.owner != server.member }.map { it.path }.toSet()
                val unapproved = state.pending.map { it.path }.toSet()
                val candidates = view.outgoing.filterKeys { it !in held && it !in unapproved }
                publish(state, view.manifest.revision, safeUploads(state, view.manifest.files.keys, candidates, blocked), editing)
            }
            SyncAction.DOWNLOAD -> {
                require(reviewedRevision == null || view.manifest.revision == reviewedRevision) {
                    "Versiunea comună s-a schimbat. Actualizează starea înainte de preluare."
                }
                val local = local(state)
                val root = state.root
                val unapproved = state.pending.map { it.path }.toSet()
                val downloaded = linkedMapOf<String, String?>()
                val downloads = view.incoming.entries.filter { it.key !in unapproved }.sortedBy { it.value != null }
                for ((path, sha) in downloads) {
                    val content = sha?.let { server.download(project, it) }
                    try {
                        workspace.rememberRemoteEdit(root, peer, path, local[path], sha)
                        val update = { workspace.applyRemote(root, path, local[path], sha, content) }
                        if (protection == null) update() else protection.updateFromServer(path, update)
                    } catch (e: SyncPathBlocked) {
                        blocked[path] = e.message.orEmpty()
                        continue
                    } catch (e: java.nio.file.FileSystemException) {
                        blocked[path] = "Fișierul local nu poate fi actualizat. Verifică dacă este deschis sau protejat."
                        continue
                    }
                    workspace.saveSyncBase(root, peer, mapOf(path to sha))
                    downloaded[path] = sha
                }
                return view(workspace.inspect(root, rememberProject = !automatic, acceptedRemote = downloaded)).copy(blockedPaths = blocked)
            }
            SyncAction.CHECK -> Unit
        }
        return view(workspace.inspect(state.root, rememberProject = !automatic)).copy(blockedPaths = blocked)
    }

    private fun safeUploads(state: WorkspaceState, remote: Set<String>, candidates: Map<String, String?>,
        blocked: MutableMap<String, String>): Map<String, String?> {
        val entries = state.files.associateBy(Entry::path)
        for ((path, sha) in candidates) {
            try {
                requireTeamPath(path)
                if (sha != null) require(entries.getValue(path).bytes <= MAX_FILE) { "Fișierul depășește limita de 16 MiB." }
            } catch (e: IllegalArgumentException) {
                blocked[path] = e.message.orEmpty()
            }
        }
        val retained = remote - candidates.filter { (path, sha) -> sha == null && path !in blocked }.keys
        val retainedDirectories = retained.flatMap(::parentPaths).toSet()
        for ((path, sha) in candidates) {
            if (sha != null && path !in blocked && (path in retainedDirectories || parentPaths(path).any { it in retained })) {
                blocked[path] = "Calea este ocupată în proiectul partajat. Mută sau redenumește elementul local."
            }
        }
        val blockedParents = blocked.keys.flatMap(::parentPaths).toSet()
        // Do not publish a partial file/folder replacement by deleting its old tree alone.
        return candidates.filterKeys { path ->
            path !in blocked && path !in blockedParents && parentPaths(path).none { it in blocked }
        }
    }

    private fun parentPaths(path: String): Sequence<String> =
        generateSequence(path.substringBeforeLast('/', "")) { it.substringBeforeLast('/', "").takeIf(String::isNotEmpty) }
            .takeWhile(String::isNotEmpty)

    fun synchronize(initial: WorkspaceState): Pair<WorkspaceState, SyncView> {
        var state = initial
        var view = view(state)
        val blocked = linkedMapOf<String, String>()
        for (approved in view.approvals) {
            val localSha=state.files.firstOrNull { it.path==approved.path }?.sha
            if (view.manifest.files[approved.path]!=approved.result || localSha==approved.result ||
                localSha !in setOf(approved.local,approved.remote)) continue
            val bytes=server.download(project,approved.result)
            val update = {
                workspace.inspect(state.root,rememberProject=false,acceptedRemote=mapOf(approved.path to localSha))
                workspace.applyRemote(state.root,approved.path,localSha,approved.result,bytes)
            }
            if(protection==null) update() else protection.updateFromServer(approved.path,update)
            workspace.saveSyncBase(state.root,peer,mapOf(approved.path to approved.result))
            workspace.clearRemoteEdit(state.root,peer,setOf(approved.path))
            state=workspace.inspect(state.root,rememberProject=false,acceptedRemote=mapOf(approved.path to approved.result))
            view=view(state)
        }
        if (view.incoming.isNotEmpty()) {
            view = transfer(state, SyncAction.DOWNLOAD, automatic = true)
            blocked.putAll(view.blockedPaths)
            state = workspace.inspect(state.root, rememberProject = false)
        }
        if (project.editable && view.outgoing.isNotEmpty()) {
            view = transfer(state, SyncAction.PUBLISH, automatic = true, editing = true)
            blocked.putAll(view.blockedPaths)
        }
        if (project.editable) {
            // One cloud merge per cycle leaves independent files free to sync on the next pass.
            for (conflict in view.conflicts) {
                if (state.pending.any { it.path == conflict.path } ||
                    view.locks.any { it.path == conflict.path && it.owner != server.member }) continue
                val proposal = automaticProposal(state, conflict) ?: continue
                resolve(workspace.inspect(state.root, rememberProject = false), conflict, ConflictChoice.MERGED, proposal)
                state = workspace.inspect(state.root, rememberProject = false)
                view = transfer(state, SyncAction.PUBLISH, automatic = true)
                blocked.putAll(view.blockedPaths)
                break
            }
        }
        return state to view.copy(blockedPaths = blocked)
    }

    private fun automaticProposal(state: WorkspaceState, conflict: TeamConflict): String? {
        val base = conflict.base ?: return null
        if (conflict.remote == null || conflict.local == null || conflict.local == base) return null
        val source = workspace.savedFile(conflict.local) ?: return null
        if (Files.size(source) > 64 * 1024) return null
        val text = try {
            conflictText(state, conflict)
        } catch (_: IllegalArgumentException) {
            return null
        } catch (_: java.nio.charset.CharacterCodingException) {
            return null
        }
        if (text.draft != null) return text.draft
        if (!conflict.path.endsWith(".json", ignoreCase = true)) return null
        if (maxOf(text.base.encodeToByteArray().size, text.local.encodeToByteArray().size,
                text.remote.encodeToByteArray().size) > 12000) return null
        return try {
            server.upload(project, conflict.local, source)
            server.proposeMerge(project, conflict)
        } catch (error: TeamRequestException) {
            if (error.status !in setOf(409, 423, 429, 503, 504)) throw error
            null
        }
    }

    fun resolve(state: WorkspaceState, conflict: TeamConflict, choice: ConflictChoice, merged: String = "") {
        val latest = view(state)
        require(conflict in latest.conflicts) { "Conflictul s-a schimbat. Actualizează lista." }
        require(latest.locks.none { it.path == conflict.path && it.owner != server.member }) {
            "Un coleg editează fișierul. Rezolvă conflictul după eliberare."
        }
        require(state.pending.none { it.path == conflict.path }) { "Salvează mai întâi varianta locală în istoric." }
        val root = state.root
        when (choice) {
            ConflictChoice.LOCAL -> {
                require(project.editable)
                publish(state, latest.manifest.revision, mapOf(conflict.path to conflict.local))
            }
            ConflictChoice.SERVER -> {
                val content = conflict.remote?.let { server.download(project, it) }
                workspace.applyRemote(root, conflict.path, conflict.local, conflict.remote, content)
                workspace.saveSyncBase(root, peer, mapOf(conflict.path to conflict.remote))
                workspace.clearRemoteEdit(root, peer, setOf(conflict.path))
                workspace.inspect(root, rememberProject = false, acceptedRemote = mapOf(conflict.path to conflict.remote))
            }
            ConflictChoice.MERGED -> {
                require(project.editable)
                val content = merged.toByteArray()
                workspace.applyRemote(root, conflict.path, conflict.local, hash(content), content)
                workspace.saveSyncBase(root, peer, mapOf(conflict.path to conflict.remote))
                workspace.clearRemoteEdit(root, peer, setOf(conflict.path))
            }
        }
    }

    fun conflictText(state: WorkspaceState, conflict: TeamConflict, suggest: Boolean = false): ConflictText {
        val before = conflict.base?.let { sha ->
            workspace.savedFile(sha)?.let(::smallText) ?: textVersion(server.download(project, sha))
        } ?: "[fișier absent]"
        val local = conflict.local?.let { sha ->
            val file = workspace.savedFile(sha) ?: workspace.workingFile(state.root, conflict.path)
            smallText(file)
        } ?: "[fișier absent]"
        val remote = conflict.remote?.let { textVersion(server.download(project, it)) } ?: "[fișier absent]"
        // JSON must be merged by keys, even when the editor changed different lines.
        var draft = if (!conflict.path.endsWith(".json", ignoreCase = true) &&
            conflict.base != null && conflict.local != null && conflict.remote != null) {
            mergeIndependentLines(before, local, remote)
        } else null
        var suggestionError = ""
        var proposed: MergeProposal? = null
        if (suggest && draft == null && conflict.base != null && conflict.local != null && conflict.remote != null &&
            maxOf(before.encodeToByteArray().size, local.encodeToByteArray().size, remote.encodeToByteArray().size) <= 12000) {
            try {
                val source = requireNotNull(workspace.savedFile(conflict.local))
                server.upload(project, conflict.local, source)
                proposed = server.propose(project, conflict)
                draft = proposed.content
                if (draft == null) suggestionError = "AI nu a confirmat o combinare sigură. Alege sau editează varianta finală."
            } catch (e: java.io.IOException) {
                suggestionError = "AI este indisponibil. Ambele versiuni sunt păstrate."
            } catch (e: TeamRequestException) {
                if (e.status !in setOf(409, 423, 429, 503, 504)) throw e
                suggestionError = "AI nu poate propune acum o combinare. Ambele versiuni sunt păstrate."
            }
        }
        val explanation = suggestionError.ifBlank {
            runCatching { server.conflictExplanation(project, conflict) }.getOrDefault("")
        }
        return ConflictText(before, local, remote, draft, proposed?.explanation?.ifBlank { explanation } ?: explanation, proposed?.id, proposed?.canDecide ?: true)
    }

    private fun publish(state: WorkspaceState, revision: Long, files: Map<String, String?>, editing: Boolean = false) {
        if (files.isEmpty()) return
        files.keys.forEach(::requireTeamPath)
        for (sha in files.values.filterNotNull().distinct()) {
            val source = requireNotNull(workspace.savedFile(sha)) { "Versiunea aprobată lipsește din istoric." }
            server.upload(project, sha, source)
        }
        server.publish(project, revision, files, editing)
        workspace.saveSyncBase(state.root, peer, files)
        workspace.clearRemoteEdit(state.root, peer, files.keys)
    }
}

internal data class ConflictText(val base: String, val local: String, val remote: String, val draft: String?,
    val explanation: String = "", val proposalId: String? = null, val canDecide: Boolean = true)

private data class LineEdit(val start: Int, val end: Int, val replacement: List<String>)

internal fun mergeIndependentLines(base: String, local: String, remote: String): String? {
    val original = base.split('\n')
    val left = local.split('\n')
    val right = remote.split('\n')
    if (maxOf(original.size, left.size, right.size) > 256) return null
    val changes = (lineEdits(original, left) + lineEdits(original, right)).distinct().sortedBy { it.start }
    if (changes.zipWithNext().any { (a, b) -> a.start == b.start || a.end > b.start }) return null
    return buildList {
        var cursor = 0
        for (change in changes) {
            addAll(original.subList(cursor, change.start))
            addAll(change.replacement)
            cursor = change.end
        }
        addAll(original.subList(cursor, original.size))
    }.joinToString("\n")
}

private fun lineEdits(base: List<String>, target: List<String>): List<LineEdit> = buildList {
    var cursor = 0
    var start = -1
    val replacement = mutableListOf<String>()
    fun finishEdit() {
        if (start >= 0) add(LineEdit(start, cursor, replacement.toList()))
        start = -1
        replacement.clear()
    }
    for ((prefix, line) in lineDiff(base, target)) {
        if (prefix == ' ') {
            finishEdit()
            cursor++
        } else {
            if (start < 0) start = cursor
            if (prefix == '-') cursor++ else replacement.add(line)
        }
    }
    finishEdit()
}

internal fun smallText(file: Path): String {
    require(Files.size(file) <= 64 * 1024) { "Previzualizarea acceptă fișiere text de până la 64 KiB." }
    return textVersion(Files.readAllBytes(file))
}

private fun textVersion(bytes: ByteArray): String {
    require(bytes.size <= 64 * 1024 && 0.toByte() !in bytes) { "Previzualizarea acceptă text UTF-8 de până la 64 KiB." }
    return bytes.decodeToString(throwOnInvalidSequence = true)
}

private fun encode(value: String) = Base64.getUrlEncoder().encodeToString(value.encodeToByteArray())
private fun decode(value: String) = Base64.getUrlDecoder().decode(value).decodeToString(throwOnInvalidSequence = true)
private fun hash(value: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value))

private val ignoredParts = setOf(".git", ".gradle", ".idea", "node_modules", "build", ".smartsync")
private val windowsDevices = Regex("(?i)(con|prn|aux|nul|com[1-9¹²³]|lpt[1-9¹²³])")

private fun requireTeamPath(path: String) {
    require(path.encodeToByteArray().size <= 1024 && path.none { it in "\\:*?\"<>|" || it.code < 32 } &&
        path.split('/').none { part ->
            part.isEmpty() || part == "." || part == ".." || part.endsWith(' ') || part.endsWith('.') ||
                part.lowercase() in ignoredParts || windowsDevices.matches(part.substringBefore('.')) ||
                part.encodeToByteArray().size > 255
        }) { "Calea „$path” nu este acceptată pentru sincronizare." }
}

internal fun inviteCode(value: String, endpoint: String = DEFAULT_ENDPOINT): String? {
    val trimmed = value.trim()
    val pattern = Regex("[A-Za-z0-9_-]{32,128}")
    if (pattern.matches(trimmed)) return trimmed
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    if (uri.userInfo != null || uri.query != null || uri.fragment != null) return null
    val host = URI(endpoint)
    val code = when {
        uri.scheme == "smartsync" && uri.host == "invite" -> uri.path?.removePrefix("/")
        uri.scheme == host.scheme && uri.host == host.host && uri.port == host.port ->
            uri.path?.takeIf { it.startsWith(host.path.removeSuffix("/api") + "/invite/") }?.substringAfterLast('/')
        else -> null
    }
    return code?.takeIf(pattern::matches)
}
