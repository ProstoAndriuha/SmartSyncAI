package smartsync

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.Instant
import java.util.HexFormat
import kotlinx.serialization.json.*

/** Link codes belong to the account and profile that generated them. */
internal class DeliveryHistory(profile: Path, account: String) {
    private val directory = profile.toAbsolutePath().resolveSibling(profile.fileName.toString() + ".deliveries")
    private val identity = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(account.encodeToByteArray()))
    private val file = directory.resolve("$identity.json")

    fun active(now: Long = Instant.now().epochSecond): List<FileDelivery> {
        if (!Files.exists(file)) return emptyList()
        return Json.parseToJsonElement(Files.readString(file)).jsonArray.map { stored ->
            val data = stored.jsonObject
            FileDelivery(data.getValue("code").jsonPrimitive.content, data.getValue("name").jsonPrimitive.content,
                data.getValue("bytes").jsonPrimitive.long, data.getValue("expires").jsonPrimitive.long,
                data.getValue("link").jsonPrimitive.content)
        }.filter { it.expires > now }
    }

    fun add(receipt: FileDelivery): List<FileDelivery> =
        (listOf(receipt) + active().filter { it.code != receipt.code }).also(::save)

    fun remove(code: String): List<FileDelivery> = active().filter { it.code != code }.also(::save)

    private fun save(items: List<FileDelivery>) {
        Files.createDirectories(directory.parent)
        val posix = Files.getFileStore(directory.parent).supportsFileAttributeView("posix")
        val dirMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
        val fileMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        if (posix) Files.createDirectories(directory, dirMode) else Files.createDirectories(directory)
        val temporary = if (posix) Files.createTempFile(directory, "history-", ".tmp", fileMode)
            else Files.createTempFile(directory, "history-", ".tmp")
        try {
            val content = buildJsonArray {
                items.forEach {
                    add(buildJsonObject {
                        put("code", it.code)
                        put("name", it.name)
                        put("bytes", it.bytes)
                        put("expires", it.expires)
                        put("link", it.link)
                    })
                }
            }
            Files.writeString(temporary, content.toString())
            Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}
