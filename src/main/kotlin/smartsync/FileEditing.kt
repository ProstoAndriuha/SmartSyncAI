package smartsync

import java.awt.Desktop
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale

internal data class RepairSource(val path: String, val sha: String, val text: String)
internal data class RepairSuggestion(val content: String?, val explanation: String)

private val repairTypes = setOf("py", "kt", "kts", "java", "js", "jsx", "ts", "tsx", "go", "rs", "c", "cpp",
    "h", "cs", "php", "rb", "sql", "json", "yaml", "yml", "toml", "xml", "html", "css", "sh", "md", "txt")
private val documentTypes = setOf("doc", "docx", "odt", "rtf", "xls", "xlsx", "ods", "ppt", "pptx", "odp")
private val privateName = Regex("(credential|password|(^|[._-])secret|\\.env)", RegexOption.IGNORE_CASE)
private fun extension(path: String) = path.substringAfterLast('.', "").lowercase(Locale.ROOT)

internal fun canSuggestRepair(path: String): Boolean =
    extension(path) in repairTypes && !privateName.containsMatchIn(path)

internal fun canOpenForEditing(file: String): Boolean = extension(file) in repairTypes || extension(file) in documentTypes

internal fun readRepairSource(workspace: Workspace, root: Path, path: String): RepairSource {
    require(canSuggestRepair(path)) { "AI poate corecta doar cod și text în formatele acceptate." }
    val local = workspace.workingFile(root, path)
    require(Files.isRegularFile(local)) { "Fișierul nu mai există." }
    val bytes = Files.newInputStream(local).use { it.readNBytes(12001) }
    require(bytes.size <= 12000 && bytes.none { it == 0.toByte() }) { "Alege un fișier text de cel mult 12.000 de octeți." }
    val text = bytes.decodeToString(throwOnInvalidSequence = true)
    require(text.isNotBlank()) { "Fișierul este gol." }
    val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    return RepairSource(path, sha, text)
}

internal fun launchEditor(file: Path) {
    val type = extension(file.fileName.toString())
    if (Desktop.isDesktopSupported()) {
        val desktop = Desktop.getDesktop()
        if (desktop.isSupported(Desktop.Action.EDIT)) {
            try {
                desktop.edit(file.toFile())
                return
            } catch (e: java.io.IOException) {
                // Some Linux desktops advertise Edit without an associated application.
            }
        }
        if (type in documentTypes) {
            desktop.open(file.toFile())
            return
        }
    }
    require(type in repairTypes) { "Nu există un editor disponibil pentru acest format." }
    val os = System.getProperty("os.name")
    if (os.startsWith("Windows")) {
        val windows = System.getenv("SystemRoot") ?: "C:\\Windows"
        ProcessBuilder(Path.of(windows, "System32", "notepad.exe").toString(), file.toString()).start()
        return
    }
    if (os.startsWith("Mac")) {
        ProcessBuilder("/usr/bin/open", "-t", file.toString()).start()
        return
    }
    val editors = listOf("kate", "kwrite", "code", "codium", "gedit", "mousepad")
    val paths = System.getenv("PATH").orEmpty().split(java.io.File.pathSeparator)
    val editor = editors.firstNotNullOfOrNull { name ->
        paths.asSequence().filter(String::isNotBlank).map { Path.of(it, name) }.firstOrNull { Files.isExecutable(it) }
    }
    check(editor != null) { "Nu am găsit un editor de text. Deschide fișierul din directorul proiectului." }
    ProcessBuilder(editor.toString(), file.toString()).redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD).start()
}
