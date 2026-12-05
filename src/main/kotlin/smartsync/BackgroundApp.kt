package smartsync

import java.io.Closeable
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID

internal class RunningApp private constructor(
    private val channel: FileChannel, private val lock: FileLock, private val focusFile: Path
) : Closeable {
    fun focusTime(): String = runCatching { Files.readString(focusFile) }.getOrDefault("")

    override fun close() {
        lock.release()
        channel.close()
    }

    companion object {
        fun acquire(profile: Path, background: Boolean, link: String? = null): RunningApp? {
            val database = profile.toAbsolutePath()
            Files.createDirectories(database.parent)
            val lockFile = database.resolveSibling(database.fileName.toString() + ".lock")
            val focusFile = database.resolveSibling(database.fileName.toString() + ".focus")
            val channel = FileChannel.open(lockFile, CREATE, WRITE)
            val lock = channel.tryLock()
            if (lock != null) return RunningApp(channel, lock, focusFile)
            channel.close()
            if (!background) {
                if (!Files.exists(focusFile) && Files.getFileStore(database.parent).supportsFileAttributeView("posix")) {
                    runCatching {
                        Files.createFile(focusFile, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                            java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")))
                    }
                }
                Files.writeString(focusFile, UUID.randomUUID().toString() + "\n" + link.orEmpty())
            }
            return null
        }
    }
}

private fun autostartFile(): Path {
    val config = System.getenv("XDG_CONFIG_HOME")?.takeIf(String::isNotBlank)?.let(Path::of)
        ?: Path.of(System.getProperty("user.home"), ".config")
    return config.resolve("autostart/smartsync-ai.desktop")
}

internal fun installAutostart() {
    if (!System.getProperty("os.name").startsWith("Linux")) return
    val launcher = System.getenv("SMARTSYNC_LAUNCHER") ?: return
    require(launcher.none { it.code < 32 })
    val escaped = launcher.replace("\\", "\\\\\\\\").replace("\"", "\\\\\"")
        .replace("$", "\\\\$").replace("%", "%%").replace(96.toChar().toString(), "\\\\" + 96.toChar())
    val file = autostartFile()
    Files.createDirectories(file.parent)
    Files.writeString(file, "[Desktop Entry]\nType=Application\nName=SmartSync AI\nExec=\"$escaped\" --background\nTerminal=false\n")
}

internal fun clearAutostart() {
    if (System.getProperty("os.name").startsWith("Linux")) Files.deleteIfExists(autostartFile())
}

internal fun notifyConflict(project: String) {
    if (System.getProperty("os.name").startsWith("Linux")) {
        runCatching { ProcessBuilder("notify-send", "SmartSync AI", "Ai un conflict de rezolvat în $project.").start() }
    }
}

internal fun installLinkHandler() {
    if (!System.getProperty("os.name").startsWith("Linux")) return
    val launcher = System.getenv("SMARTSYNC_LAUNCHER") ?: return
    if (launcher.any { it.code < 32 || it == '"' || it == '\\' }) return
    val data = System.getenv("XDG_DATA_HOME")?.takeIf(String::isNotBlank)?.let(Path::of)
        ?: Path.of(System.getProperty("user.home"), ".local", "share")
    val entry = data.resolve("applications/smartsync-ai-link.desktop")
    Files.createDirectories(entry.parent)
    val escaped = launcher.replace("%", "%%").replace("$", "\\\\$")
    Files.writeString(entry, "[Desktop Entry]\nType=Application\nName=SmartSync AI\nNoDisplay=true\n" +
        "Exec=\"$escaped\" %u\nMimeType=x-scheme-handler/smartsync;\nTerminal=false\n")
    ProcessBuilder("xdg-mime", "default", entry.fileName.toString(), "x-scheme-handler/smartsync")
        .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
}
