package smartsync

import com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE
import com.sun.nio.file.ExtendedOpenOption.NOSHARE_WRITE
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.concurrent.TimeUnit

internal data class SavedFileProtection(val fileKey: String, val original: String)

internal class LocalEditProtection(private val workspace: Workspace, private val root: Path) {
    private val os = System.getProperty("os.name")
    private val windows = os.startsWith("Windows")
    private val mac = os.startsWith("Mac")
    private val handles = mutableMapOf<String, FileChannel>()
    private var activePaths = emptySet<String>()
    private val writePermissions = setOf(PosixFilePermission.OWNER_WRITE, PosixFilePermission.GROUP_WRITE,
        PosixFilePermission.OTHERS_WRITE)

    @Synchronized
    fun reconcile(locks: List<TeamLock>, member: String, now: Long = Instant.now().epochSecond): Set<String> {
        val desired = locks.filter { it.owner != member && it.expires > now }.mapTo(mutableSetOf(), TeamLock::path)
        activePaths = desired
        val saved = if (windows) emptyMap() else workspace.localEditLocks(root)
        val failures = mutableSetOf<String>()
        for (path in (saved.keys + handles.keys) - desired) {
            try {
                handles.remove(path)?.close()
                saved[path]?.let { restore(path, it) }
            } catch (_: Exception) {
                failures += path
            }
        }
        for (path in desired) {
            try {
                protect(path, saved[path])
            } catch (_: Exception) {
                failures += path
            }
        }
        return failures
    }

    @Synchronized
    fun updateFromServer(path: String, apply: () -> Unit) {
        handles.remove(path)?.close()
        if (!windows) workspace.localEditLocks(root)[path]?.let { restore(path, it) }
        try {
            apply()
        } finally {
            // A watcher retries protection if an editor opened the new file during replacement.
            if (path in activePaths) runCatching { protect(path, null) }
        }
    }

    private fun protect(path: String, saved: SavedFileProtection?) {
        val file = workspace.workingFile(root, path)
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return
        if (windows) {
            if (path !in handles) handles[path] = FileChannel.open(file, READ, NOSHARE_WRITE, NOSHARE_DELETE, NOFOLLOW_LINKS)
            return
        }
        val key = fileKey(file)
        val previous = saved?.takeIf { it.fileKey == key }
        if (previous == null && saved != null) workspace.saveLocalEditLock(root, path, null)
        protectUnix(path, file, key, previous)
    }

    private fun protectUnix(path: String, file: Path, key: String, previous: SavedFileProtection?) {
        require(Files.getAttribute(file, "unix:nlink", NOFOLLOW_LINKS) == 1) { "Fișierul are mai multe legături." }
        if (mac) {
            if (macFlags(file) and 0x2L != 0L) return
            if (previous == null) workspace.saveLocalEditLock(root, path, SavedFileProtection(key, "uchg"))
            command("/bin/chflags", "-h", "uchg", file.toString())
        } else {
            val current = Files.getPosixFilePermissions(file, NOFOLLOW_LINKS)
            val protected = current - writePermissions
            if (protected == current) return
            if (previous == null) workspace.saveLocalEditLock(root, path,
                SavedFileProtection(key, PosixFilePermissions.toString(current)))
            Files.setPosixFilePermissions(file, protected)
        }
    }

    private fun restore(path: String, saved: SavedFileProtection) {
        // Keep the record when the drive is unavailable so it can be restored when reconnected.
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return
        val file = try {
            workspace.workingFile(root, path)
        } catch (_: SyncPathBlocked) {
            return
        }
        if (Files.isRegularFile(file, NOFOLLOW_LINKS) && fileKey(file) == saved.fileKey) {
            if (saved.original == "uchg") {
                if (macFlags(file) and 0x2L != 0L) command("/bin/chflags", "-h", "nouchg", file.toString())
            } else {
                val previousWrites = PosixFilePermissions.fromString(saved.original).intersect(writePermissions)
                val current = Files.getPosixFilePermissions(file, NOFOLLOW_LINKS)
                Files.setPosixFilePermissions(file, current + previousWrites)
            }
        }
        workspace.saveLocalEditLock(root, path, null)
    }

    private fun fileKey(file: Path): String {
        val attrs = Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        return requireNotNull(attrs.fileKey()).toString() + ":" + attrs.creationTime()
    }

    private fun macFlags(file: Path): Long = command("/usr/bin/stat", "-f", "%Uf", file.toString()).trim().toLong()

    private fun command(vararg args: String): String {
        val process = ProcessBuilder(*args).redirectErrorStream(true).start()
        if (!process.waitFor(3, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("Sistemul de fișiere nu răspunde.")
        }
        check(process.exitValue() == 0) { "Sistemul de fișiere a refuzat protecția." }
        return process.inputStream.bufferedReader().use { it.readText() }
    }
}
