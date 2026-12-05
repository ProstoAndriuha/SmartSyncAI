package smartsync

import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat

internal class ProjectRootChanged : IllegalStateException(
    "Directorul local a fost înlocuit. Reconectează-l din Proiecte înainte de sincronizare."
)

internal class ProjectRootIdentity(profile: Path, account: String, private val root: Path) {
    private val directory = profile.toAbsolutePath().resolveSibling(profile.fileName.toString() + ".roots")
    private val name = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("$account\n$root".encodeToByteArray()))
    private val record = directory.resolve(name)

    private fun currentKey(): String {
        val attributes = Files.readAttributes(root, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!attributes.isDirectory) throw ProjectRootChanged()
        return attributes.fileKey()?.toString() ?: "directory-without-file-key"
    }

    private fun savedKey(): String? = if (Files.isRegularFile(record, NOFOLLOW_LINKS)) Files.readString(record) else null

    fun verify(workspace: Workspace, peer: String) {
        val current = currentKey()
        val saved = savedKey()
        if (saved != null) {
            if (current != saved) throw ProjectRootChanged()
            return
        }
        // A prior release may have a baseline but no root identity yet. Avoid adopting an empty mount point.
        if (workspace.syncBase(root, peer).isNotEmpty() && !hasTrackedFiles(workspace)) throw ProjectRootChanged()
        remember(current)
    }

    /** The user chose this folder explicitly. A replacement must pull the project afresh. */
    fun reconnect(workspace: Workspace, peer: String) {
        val current = currentKey()
        if (savedKey() != current) {
            val previous = workspace.syncBase(root, peer)
            workspace.clearRemoteEdit(root, peer, workspace.remoteEditContexts(root, peer).keys)
            workspace.saveSyncBase(root, peer, previous.keys.associateWith { null })
        }
        remember(current)
    }

    private fun remember(key: String) {
        Files.createDirectories(directory)
        val temp = Files.createTempFile(directory, "root-", ".tmp")
        try {
            Files.writeString(temp, key)
            Files.move(temp, record, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun hasTrackedFiles(workspace: Workspace): Boolean {
        var found = false
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes) =
                if (dir != root && workspace.ignoredEvent(dir)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile && !workspace.ignoredEvent(file)) {
                    found = true
                    return FileVisitResult.TERMINATE
                }
                return FileVisitResult.CONTINUE
            }
        })
        return found
    }
}
