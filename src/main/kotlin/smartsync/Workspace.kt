package smartsync

import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds.*
import java.nio.file.WatchService
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.sql.DriverManager
import java.util.HexFormat
import org.sqlite.SQLiteConfig
import kotlin.io.path.invariantSeparatorsPathString

data class Entry(val path: String, val bytes: Long, val sha: String)
data class Change(val path: String, val kind: String)
data class FileVersion(val path: String, val kind: String, val before: String?, val after: String?)
data class Revision(val id: Long, val time: Long, val files: List<FileVersion>)
data class WorkspaceState(val root: Path, val files: List<Entry>, val pending: List<Change>, val automatic: Boolean,
    val versions: List<FileVersion>, val directories: List<String> = emptyList())

internal data class ProjectMount(val root: Path, val project: TeamProject)

internal class SyncPathBlocked(message: String) : IllegalArgumentException(message)

class Workspace(private val database: Path) {
    private val ignored = setOf(".git", ".gradle", ".idea", "node_modules", "build", ".smartsync")
    private val archive = database.toAbsolutePath().normalize().resolveSibling("${database.fileName}.objects")
    private val sqlite = SQLiteConfig().apply {
        setBusyTimeout(8000)
        setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE)
    }
    private fun connect() = DriverManager.getConnection("jdbc:sqlite:$database", sqlite.toProperties())

    init {
        Files.createDirectories(database.toAbsolutePath().parent)
        connect().use { connection ->
            connection.createStatement().use {
                it.execute("CREATE TABLE IF NOT EXISTS workspace(root TEXT PRIMARY KEY, automatic INTEGER NOT NULL)")
                it.execute("CREATE TABLE IF NOT EXISTS manifest(root TEXT, path TEXT, sha TEXT NOT NULL, PRIMARY KEY(root,path))")
                it.execute("CREATE TABLE IF NOT EXISTS recent_projects(root TEXT PRIMARY KEY, opened_at INTEGER NOT NULL)")
                it.execute("CREATE TABLE IF NOT EXISTS revision(id INTEGER PRIMARY KEY, root TEXT NOT NULL, created_at INTEGER NOT NULL)")
                it.execute("CREATE TABLE IF NOT EXISTS remote_edit_context(root TEXT, peer TEXT, path TEXT, base TEXT NOT NULL, received TEXT, PRIMARY KEY(root,peer,path))")
                it.execute("CREATE TABLE IF NOT EXISTS sync_base(root TEXT, peer TEXT, path TEXT, sha TEXT NOT NULL, PRIMARY KEY(root,peer,path))")
                it.execute("CREATE TABLE IF NOT EXISTS team_link(root TEXT, account TEXT, project TEXT NOT NULL, name TEXT NOT NULL, role TEXT NOT NULL, PRIMARY KEY(root,account))")
                it.execute("CREATE TABLE IF NOT EXISTS local_edit_lock(root TEXT, path TEXT, file_key TEXT NOT NULL, original TEXT NOT NULL, PRIMARY KEY(root,path))")
                it.execute("CREATE INDEX IF NOT EXISTS team_link_project ON team_link(account,project)")
                it.execute("CREATE INDEX IF NOT EXISTS revision_root ON revision(root, id)")
                it.execute("CREATE TABLE IF NOT EXISTS revision_file(revision_id INTEGER NOT NULL, path TEXT NOT NULL, kind TEXT NOT NULL, old_sha TEXT, new_sha TEXT, PRIMARY KEY(revision_id,path))")
            }
        }
    }

    internal fun localEditLocks(root: Path): Map<String, SavedFileProtection> = connect().use { connection ->
        connection.prepareStatement("SELECT path,file_key,original FROM local_edit_lock WHERE root=?").use {
            it.setString(1, root.toString())
            it.executeQuery().use { rows ->
                buildMap { while (rows.next()) put(rows.getString(1), SavedFileProtection(rows.getString(2), rows.getString(3))) }
            }
        }
    }

    internal fun saveLocalEditLock(root: Path, path: String, saved: SavedFileProtection?) = connect().use { connection ->
        val sql = if (saved == null) "DELETE FROM local_edit_lock WHERE root=? AND path=?"
            else "INSERT INTO local_edit_lock(root,path,file_key,original) VALUES(?,?,?,?)"
        connection.prepareStatement(sql).use {
            it.setString(1, root.toString())
            it.setString(2, path)
            if (saved != null) {
                it.setString(3, saved.fileKey)
                it.setString(4, saved.original)
            }
            it.executeUpdate()
        }
    }

    fun recentProjects(): List<Path> = connect().use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT root FROM recent_projects ORDER BY opened_at DESC LIMIT 12").use { rows ->
                buildList { while (rows.next()) add(Path.of(rows.getString(1))) }
            }
        }
    }

    internal fun automaticMode(root: Path): Boolean? = connect().use { connection ->
        connection.prepareStatement("SELECT automatic FROM workspace WHERE root=?").use {
            it.setString(1, root.toString())
            it.executeQuery().use { row -> if (row.next()) row.getBoolean(1) else null }
        }
    }

    fun inspect(folder: Path, mode: Boolean? = null, approve: WorkspaceState? = null, rememberProject: Boolean = true,
        acceptedRemote: Map<String, String?> = emptyMap()): WorkspaceState {
        val root = folder.toRealPath()
        require(Files.isDirectory(root)) { "Selectează un director." }
        val directories = mutableListOf<String>()
        val files = scan(root, directories)
        return connect().use { connection ->
            connection.autoCommit = false
            val saved = connection.prepareStatement("SELECT automatic FROM workspace WHERE root=?").use {
                it.setString(1, root.toString())
                it.executeQuery().use { rows -> if (rows.next()) rows.getBoolean(1) else false }
            }
            val automatic = mode ?: saved
            if (mode != null) connection.prepareStatement("INSERT OR REPLACE INTO workspace VALUES (?,?)").use {
                it.setString(1, root.toString()); it.setBoolean(2, mode); it.executeUpdate()
            }
            val baseline = connection.prepareStatement("SELECT path,sha FROM manifest WHERE root=?").use {
                it.setString(1, root.toString())
                it.executeQuery().use { rows -> buildMap { while (rows.next()) put(rows.getString(1), rows.getString(2)) } }
            }
            val current = files.associate { it.path to it.sha }
            val pending = (baseline.keys + current.keys).sorted().mapNotNull { path ->
                when {
                    path !in current -> Change(path, "Șters")
                    path !in baseline -> Change(path, "Nou")
                    baseline[path] != current[path] -> Change(path, "Modificat")
                    else -> null
                }
            }
            val versions = pending.map { FileVersion(it.path, it.kind, baseline[it.path], current[it.path]) }
            if (approve != null) {
                require(approve.root == root && approve.files == files && approve.versions == versions) {
                    "Fișierele s-au schimbat după scanare. Scanează din nou."
                }
            }
            // Old manifests contain hashes only. Preserve content that still matches those hashes.
            for (file in files) {
                if (baseline[file.path] == file.sha) saveBlob(root, file.path, file.sha)
            }
            val accepted = if (approve != null || automatic) versions else versions.filter {
                it.path in acceptedRemote && acceptedRemote[it.path] == it.after
            }
            if (accepted.isNotEmpty()) {
                for (version in accepted) {
                    version.after?.let { saveBlob(root, version.path, it) }
                }
                val revision = connection.prepareStatement(
                    "INSERT INTO revision(root,created_at) VALUES (?,?) RETURNING id"
                ).use {
                    it.setString(1, root.toString())
                    it.setLong(2, System.currentTimeMillis())
                    it.executeQuery().use { rows -> check(rows.next()); rows.getLong(1) }
                }
                connection.prepareStatement("INSERT INTO revision_file VALUES (?,?,?,?,?)").use { insert ->
                    for (version in accepted) {
                        insert.setLong(1, revision)
                        insert.setString(2, version.path)
                        insert.setString(3, version.kind)
                        insert.setString(4, version.before)
                        insert.setString(5, version.after)
                        insert.addBatch()
                    }
                    insert.executeBatch()
                }
                connection.prepareStatement("DELETE FROM manifest WHERE root=? AND path=?").use { remove ->
                    connection.prepareStatement("INSERT OR REPLACE INTO manifest VALUES (?,?,?)").use { insert ->
                        for (version in accepted) {
                            val statement = if (version.after == null) remove else insert
                            statement.setString(1, root.toString())
                            statement.setString(2, version.path)
                            if (version.after != null) statement.setString(3, version.after)
                            statement.addBatch()
                        }
                        remove.executeBatch()
                        insert.executeBatch()
                    }
                }
            }
            if (rememberProject) connection.prepareStatement("INSERT OR REPLACE INTO recent_projects VALUES (?,?)").use {
                it.setString(1, root.toString())
                it.setLong(2, System.currentTimeMillis())
                it.executeUpdate()
            }
            connection.commit()
            val acceptedPaths = accepted.map(FileVersion::path).toSet()
            WorkspaceState(root, files, pending.filter { it.path !in acceptedPaths }, automatic,
                versions.filter { it.path !in acceptedPaths }, directories.sorted())
        }
    }

    fun history(root: Path): List<Revision> = connect().use { connection ->
        connection.prepareStatement("""
            SELECT r.id,r.created_at,f.path,f.kind,f.old_sha,f.new_sha FROM revision r
            JOIN revision_file f ON f.revision_id=r.id WHERE r.root=? ORDER BY r.id DESC,f.path
        """.trimIndent()).use {
            it.setString(1, root.toString())
            it.executeQuery().use { rows ->
                val revisions = linkedMapOf<Pair<Long, Long>, MutableList<FileVersion>>()
                while (rows.next()) {
                    revisions.getOrPut(rows.getLong(1) to rows.getLong(2), ::mutableListOf).add(
                        FileVersion(rows.getString(3), rows.getString(4), rows.getString(5), rows.getString(6))
                    )
                }
                revisions.map { (revision, files) -> Revision(revision.first, revision.second, files) }
            }
        }
    }

    fun savedFile(sha: String): Path? {
        require(sha.matches(Regex("[0-9a-f]{64}")))
        val file = archive.resolve(sha)
        return file.takeIf { Files.isRegularFile(it, NOFOLLOW_LINKS) }
    }

    fun workingFile(root: Path, relative: String): Path {
        val target = root.resolve(relative).normalize()
        require(target != root && target.startsWith(root) && !target.startsWith(archive) &&
            target != database.toAbsolutePath().normalize()) { "Cale în afara proiectului." }
        var current = root
        for (part in root.relativize(target)) {
            current = current.resolve(part)
            if (Files.isSymbolicLink(current) ||
                (Files.exists(current, NOFOLLOW_LINKS) && current.toRealPath() != current)) {
                throw SyncPathBlocked("Calea conține o redirecționare locală.")
            }
        }
        return target
    }

    fun restore(root: Path, version: FileVersion, sha: String, expected: String?) {
        require(sha == version.before || sha == version.after)
        val source = requireNotNull(savedFile(sha)) { "Copia versiunii este indisponibilă." }
        replaceFile(root, version.path, expected, sha) { Files.copy(source, it, REPLACE_EXISTING) }
        acceptReviewedEdit(root, version.path)
    }

    internal fun applyCorrection(root: Path, source: RepairSource, content: String): WorkspaceState {
        checkedFile(root, source.path, source.sha)
        inspect(root, acceptedRemote = mapOf(source.path to source.sha))
        val bytes = content.encodeToByteArray()
        val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        replaceFile(root, source.path, source.sha, sha) { Files.write(it, bytes) }
        acceptReviewedEdit(root, source.path)
        return inspect(root)
    }

    internal fun applyRemote(root: Path, relative: String, expected: String?, sha: String?, content: ByteArray?) {
        if (sha != null) {
            val target = workingFile(root, relative)
            val fill: (Path) -> Unit = { Files.write(it, requireNotNull(content)) }
            if (expected == null && Files.isDirectory(target, NOFOLLOW_LINKS)) {
                replaceRemoteDirectory(root, relative, target, sha, fill)
            } else replaceFile(root, relative, expected, sha, fill)
            return
        }
        val target = checkedFile(root, relative, expected)
        if (expected != null) Files.delete(target)
    }

    private fun emptyDirectories(target: Path, relative: String): List<Path> {
        val blocked = "Directorul local „$relative” conține elemente. Mută-l înainte de a prelua fișierul."
        val directories = mutableListOf<Path>()
        Files.walkFileTree(target, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (ignoredEvent(path) || path.fileName.toString().startsWith(".")) throw SyncPathBlocked(blocked)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                throw SyncPathBlocked(blocked)
            }

            override fun postVisitDirectory(path: Path, error: java.io.IOException?): FileVisitResult {
                if (error != null) throw error
                directories.add(path)
                return FileVisitResult.CONTINUE
            }
        })
        return directories
    }

    private fun replaceRemoteDirectory(root: Path, relative: String, target: Path, sha: String, fill: (Path) -> Unit) {
        emptyDirectories(target, relative)
        val staging = Files.createTempDirectory(target.parent, ".smartsync-checkout-")
        val previous = staging.resolve(target.fileName)
        var placed = false
        try {
            // Move the tree aside before writing. Never delete at the working path where an editor might create a file.
            Files.move(target, previous, ATOMIC_MOVE)
            val directories = emptyDirectories(previous, relative)
            replaceFile(root, relative, null, sha, fill)
            placed = true
            for (directory in directories) {
                if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) {
                    throw SyncPathBlocked("Directorul s-a schimbat. Copia locală a rămas în $previous.")
                }
                Files.delete(directory)
            }
        } catch (e: Exception) {
            if (Files.exists(previous, NOFOLLOW_LINKS)) {
                if (!placed) {
                    try {
                        Files.move(previous, target)
                    } catch (_: java.io.IOException) {
                        throw SyncPathBlocked("Calea s-a schimbat. Copia locală a rămas în $previous.")
                    }
                } else {
                    throw SyncPathBlocked("Fișierul a fost preluat. Copia locală a rămas în $previous.")
                }
            }
            throw e
        } finally {
            if (!Files.exists(previous, NOFOLLOW_LINKS)) Files.deleteIfExists(staging)
        }
    }

    private fun checkedFile(root: Path, relative: String, expected: String?): Path {
        val target = workingFile(root, relative)
        for (parent in generateSequence(target.parent) { it.parent }.takeWhile { it != root }) {
            if (Files.exists(parent, NOFOLLOW_LINKS) && !Files.isDirectory(parent, NOFOLLOW_LINKS)) {
                throw SyncPathBlocked("Un fișier local ocupă un director necesar pentru „$relative”.")
            }
        }
        val observed = if (Files.exists(target, NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(target, NOFOLLOW_LINKS)) {
                throw SyncPathBlocked("Calea „$relative” este ocupată de un director sau de un fișier special.")
            }
            digest(target)
        } else null
        if (observed != expected) throw SyncPathBlocked("Fișierul „$relative” s-a schimbat. Se va scana din nou.")
        return target
    }

    private fun replaceFile(root: Path, relative: String, expected: String?, sha: String, fill: (Path) -> Unit) {
        val target = checkedFile(root, relative, expected)
        Files.createDirectories(target.parent)
        val temp = Files.createTempFile(target.parent, ".smartsync-", ".tmp")
        try {
            fill(temp)
            check(digest(temp) == sha) { "Amprenta fișierului nu corespunde." }
            checkedFile(root, relative, expected)
            if (expected == null) {
                // Moving without replacement keeps a file created after the last scan.
                try {
                    Files.move(temp, target)
                } catch (_: FileAlreadyExistsException) {
                    throw SyncPathBlocked("Fișierul „$relative” a apărut după scanare.")
                }
            } else Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    internal fun linkedProject(root: Path, account: String): TeamProject? =
        linkedProjects(account).firstOrNull { it.root == root }?.project

    internal fun linkedProjects(account: String): List<ProjectMount> = connect().use { connection ->
        connection.prepareStatement("""
            SELECT t.root,t.project,t.name,t.role FROM team_link t
            LEFT JOIN recent_projects r ON r.root=t.root
            WHERE t.account=? ORDER BY COALESCE(r.opened_at,0) DESC,t.root
        """.trimIndent()).use {
            it.setString(1, account)
            it.executeQuery().use { rows ->
                buildList {
                    while (rows.next()) {
                        val role = rows.getString(4)
                        add(ProjectMount(Path.of(rows.getString(1)),
                            TeamProject(rows.getString(2), rows.getString(3), role != "reader", role == "owner", role == "admin")))
                    }
                }.groupBy { it.project.id }.values.map { copies ->
                    copies.firstOrNull { Files.isDirectory(it.root) } ?: copies.first()
                }
            }
        }
    }

    internal fun unlinkProject(account: String, project: TeamProject, root: Path? = null) =
        connect().use { connection ->
            val sql = "DELETE FROM team_link WHERE account=? AND project=?" + if (root != null) " AND root=?" else ""
            connection.prepareStatement(sql).use {
                it.setString(1, account)
                it.setString(2, project.id)
                if (root != null) it.setString(3, root.toString())
                it.executeUpdate()
            }
        }

    internal fun updateProjectMembership(root: Path, account: String, project: TeamProject) =
        connect().use { connection ->
            connection.prepareStatement("UPDATE team_link SET name=?,role=? WHERE root=? AND account=? AND project=?").use {
                it.setString(1, project.name)
                it.setString(2, project.roleName)
                it.setString(3, root.toString())
                it.setString(4, account)
                it.setString(5, project.id)
                it.executeUpdate()
            }
        }

    internal fun linkProject(root: Path, account: String, project: TeamProject) {
        val canonical = root.toRealPath()
        require(Files.isDirectory(canonical)) { "Alege un director." }
        connect().use { connection ->
            connection.autoCommit = false
            connection.prepareStatement("SELECT root,name FROM team_link WHERE account=? AND project<>?").use {
                it.setString(1, account)
                it.setString(2, project.id)
                it.executeQuery().use { rows ->
                    while (rows.next()) {
                        val other = Path.of(rows.getString(1))
                        require(!canonical.startsWith(other) && !other.startsWith(canonical)) {
                            "Acest director se suprapune cu proiectul „" + rows.getString(2) + "”. Alege alt director."
                        }
                    }
                }
            }
            connection.prepareStatement("DELETE FROM team_link WHERE account=? AND project=? AND root<>?").use {
                it.setString(1, account)
                it.setString(2, project.id)
                it.setString(3, canonical.toString())
                it.executeUpdate()
            }
            connection.prepareStatement("INSERT OR REPLACE INTO team_link VALUES (?,?,?,?,?)").use {
                it.setString(1, canonical.toString())
                it.setString(2, account)
                it.setString(3, project.id)
                it.setString(4, project.name)
                it.setString(5, project.roleName)
                it.executeUpdate()
            }
            connection.commit()
        }
    }

    private fun acceptReviewedEdit(root: Path, path: String) = connect().use { db ->
        db.prepareStatement("DELETE FROM remote_edit_context WHERE root=? AND path=?").use {
            it.setString(1, root.toString())
            it.setString(2, path)
            it.executeUpdate()
        }
    }

    internal data class RemoteEditContext(val base: String, val received: String?)

    internal fun remoteEditContexts(root: Path, peer: String): Map<String, RemoteEditContext> = connect().use { db ->
        db.prepareStatement("SELECT path,base,received FROM remote_edit_context WHERE root=? AND peer=?").use {
            it.setString(1, root.toString())
            it.setString(2, peer)
            it.executeQuery().use { rows ->
                buildMap { while (rows.next()) put(rows.getString(1), RemoteEditContext(rows.getString(2), rows.getString(3))) }
            }
        }
    }

    internal fun rememberRemoteEdit(root: Path, peer: String, path: String, before: String?, after: String?) {
        if (before == null) return
        connect().use { db ->
            db.prepareStatement("""INSERT INTO remote_edit_context VALUES(?,?,?,?,?)
                ON CONFLICT(root,peer,path) DO UPDATE SET
                base=CASE WHEN remote_edit_context.received=excluded.base THEN remote_edit_context.base ELSE excluded.base END,
                received=excluded.received""").use {
                it.setString(1, root.toString())
                it.setString(2, peer)
                it.setString(3, path)
                it.setString(4, before)
                it.setString(5, after)
                it.executeUpdate()
            }
        }
    }

    internal fun clearRemoteEdit(root: Path, peer: String, paths: Set<String>) = connect().use { db ->
        db.prepareStatement("DELETE FROM remote_edit_context WHERE root=? AND peer=? AND path=?").use {
            for (path in paths) {
                it.setString(1, root.toString())
                it.setString(2, peer)
                it.setString(3, path)
                it.addBatch()
            }
            it.executeBatch()
        }
    }

    internal fun syncBase(root: Path, peer: String): Map<String, String> = connect().use { connection ->
        connection.prepareStatement("SELECT path, sha FROM sync_base WHERE root=? AND peer=?").use {
            it.setString(1, root.toString())
            it.setString(2, peer)
            it.executeQuery().use { rows -> buildMap { while (rows.next()) put(rows.getString(1), rows.getString(2)) } }
        }
    }

    internal fun saveSyncBase(root: Path, peer: String, files: Map<String, String?>) {
        connect().use { connection ->
            connection.autoCommit = false
            connection.prepareStatement("DELETE FROM sync_base WHERE root=? AND peer=? AND path=?").use { remove ->
                connection.prepareStatement("INSERT OR REPLACE INTO sync_base VALUES (?,?,?,?)").use { save ->
                    for ((path, sha) in files) {
                        val statement = if (sha == null) remove else save
                        statement.setString(1, root.toString())
                        statement.setString(2, peer)
                        statement.setString(3, path)
                        if (sha != null) statement.setString(4, sha)
                        statement.addBatch()
                    }
                    remove.executeBatch()
                    save.executeBatch()
                }
            }
            connection.commit()
        }
    }

    private fun saveBlob(root: Path, relative: String, sha: String) {
        if (savedFile(sha) != null) return
        Files.createDirectories(archive)
        val temp = Files.createTempFile(archive, "snapshot-", ".tmp")
        try {
            Files.copy(workingFile(root, relative), temp, REPLACE_EXISTING)
            check(digest(temp) == sha) { "Fișierul s-a schimbat după scanare. Scanează din nou." }
            Files.move(temp, archive.resolve(sha), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    fun createFolder(root: Path, directory: String, name: String) {
        Files.createDirectory(newEntry(root, directory, name))
    }

    fun importFile(root: Path, directory: String, source: Path) {
        require(Files.isRegularFile(source)) { "Selectează un fișier." }
        val target = newEntry(root, directory, source.fileName.toString())
        val temp = Files.createTempFile(target.parent, ".smartsync-import-", ".tmp")
        try {
            Files.copy(source, temp, REPLACE_EXISTING)
            workingFile(root, root.relativize(target).invariantSeparatorsPathString)
            Files.move(temp, target)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun newEntry(root: Path, directory: String, name: String): Path {
        require(name.isNotBlank() && name !in setOf(".", "..") && name.none { it in "/\\:" } && name !in ignored) {
            "Alege un nume disponibil în proiect."
        }
        val target = workingFile(root, listOf(directory, name).filter(String::isNotEmpty).joinToString("/"))
        require(!Files.exists(target, NOFOLLOW_LINKS)) { "Există deja un element cu acest nume." }
        return target
    }

    internal fun watch(state: WorkspaceState): WatchService {
        val watcher = state.root.fileSystem.newWatchService()
        try {
            for (path in listOf(state.root) + state.directories.map(state.root::resolve)) {
                if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
                    path.register(watcher, ENTRY_CREATE, ENTRY_MODIFY, ENTRY_DELETE)
                }
            }
            return watcher
        } catch (e: Exception) {
            watcher.close()
            throw e
        }
    }

    internal fun ignoredEvent(path: Path): Boolean =
        path.fileName.toString() in ignored ||
            path.fileName.toString().let { it.startsWith(".smartsync-checkout-") || it.startsWith(".smartsync-") && it.endsWith(".tmp") } ||
            path.startsWith(archive) || path.normalize().toString().startsWith(database.toAbsolutePath().normalize().toString())

    private fun scan(root: Path, directories: MutableList<String>): List<Entry> {
        val files = mutableListOf<Entry>()
        fun visit(directory: Path) {
            Files.newDirectoryStream(directory).use { entries ->
                for (path in entries) {
                    if (Files.isSymbolicLink(path) || ignoredEvent(path)) continue
                    if (Files.isDirectory(path)) {
                        if (path.toRealPath() == path) {
                            directories += root.relativize(path).invariantSeparatorsPathString
                            visit(path)
                        }
                    }
                    else if (Files.isRegularFile(path)) {
                        files += Entry(root.relativize(path).invariantSeparatorsPathString, Files.size(path),
                            digest(path))
                    }
                }
            }
        }
        visit(root)
        return files.sortedBy { it.path }
    }
}

private fun digest(path: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(path).use { input ->
        val buffer = ByteArray(65536)
        while (true) {
            val size = input.read(buffer)
            if (size < 0) break
            digest.update(buffer, 0, size)
        }
    }
    return HexFormat.of().formatHex(digest.digest())
}
