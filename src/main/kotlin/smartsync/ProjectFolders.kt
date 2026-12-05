package smartsync

import java.nio.file.Path

internal fun invitationFolder(project: TeamProject, member: String,
    home: Path = Path.of(System.getProperty("user.home"))): Path {
    val name = project.name.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").trim().take(50).ifBlank { "Proiect" }
    val account = member.replace(Regex("[^a-z0-9_-]"), "_").take(48)
    return home.resolve("SmartSync").resolve("Proiect-" + name + "-" + project.id.takeLast(8) + "-" + account)
}
