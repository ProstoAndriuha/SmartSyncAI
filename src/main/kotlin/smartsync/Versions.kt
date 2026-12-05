package smartsync

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.HexFormat

private data class Comparison(val lines: List<DiffLine> = emptyList(), val message: String? = null,
    val oldSaved: Boolean = false, val newSaved: Boolean = false)

data class DiffLine(val prefix: Char, val text: String)

internal fun lineDiff(before: List<String>, after: List<String>): List<DiffLine> {
    val common = Array(before.size + 1) { IntArray(after.size + 1) }
    for (i in before.indices.reversed()) {
        for (j in after.indices.reversed()) {
            common[i][j] = if (before[i] == after[j]) 1 + common[i + 1][j + 1]
                else maxOf(common[i + 1][j], common[i][j + 1])
        }
    }
    return buildList {
        var i = 0
        var j = 0
        while (i < before.size || j < after.size) {
            when {
                i < before.size && j < after.size && before[i] == after[j] -> add(DiffLine(' ', before[i++])).also { j++ }
                i < before.size && (j == after.size || common[i + 1][j] >= common[i][j + 1]) -> add(DiffLine('-', before[i++]))
                else -> add(DiffLine('+', after[j++]))
            }
        }
    }
}

private fun compare(workspace: Workspace, root: Path, version: FileVersion, pending: Boolean): Comparison {
    val oldFile = version.before?.let(workspace::savedFile)
    val newFile = version.after?.let {
        if (pending) workspace.workingFile(root, version.path) else workspace.savedFile(it)
    }
    val oldSaved = oldFile != null
    val newSaved = newFile != null && !pending
    fun read(file: Path?, sha: String?): List<String> {
        if (sha == null) return emptyList()
        require(file != null) { "Copia versiunii nu există în arhiva locală." }
        val bytes = Files.newInputStream(file).use { it.readNBytes(128 * 1024 + 1) }
        require(bytes.size <= 128 * 1024) { "Comparația text este disponibilă până la 128 KiB pe versiune." }
        val actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        require(actual == sha) { "Conținutul diferă de versiunea scanată. Verifică fișierul și scanează din nou." }
        require(bytes.none { it == 0.toByte() }) { "Fișier binar. Compară amprentele SHA-256." }
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        val lines = if (text.isEmpty()) emptyList() else text.split('\n')
        require(lines.size <= 1000) { "Comparația text este disponibilă până la 1.000 de linii pe versiune." }
        return lines
    }
    return try {
        val diff = lineDiff(read(oldFile, version.before), read(newFile, version.after))
        Comparison(diff, if (diff.isEmpty()) "Fișier gol." else null, oldSaved, newSaved)
    } catch (_: java.nio.charset.CharacterCodingException) {
        Comparison(message = "Comparația pe linii necesită text UTF-8.", oldSaved = oldSaved, newSaved = newSaved)
    } catch (e: Exception) {
        Comparison(message = e.message ?: "Fișierul nu poate fi citit.", oldSaved = oldSaved, newSaved = newSaved)
    }
}

private val historyDate = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss")
    .withZone(ZoneId.systemDefault())

@Composable
internal fun VersionPanel(database: Path, state: WorkspaceState, review: Boolean, initialPath: String?,
    revisions: List<Revision>, idle: Boolean, onApprove: () -> Unit, onRestore: (FileVersion, String, String) -> Unit) {
    var revisionId by remember { mutableStateOf<Long?>(null) }
    val revision = revisions.firstOrNull { it.id == revisionId } ?: revisions.firstOrNull()
    val versions = if (review) state.versions else revision?.files.orEmpty()
    var path by remember(revision?.id, initialPath) { mutableStateOf(if (review) initialPath else null) }
    val version = versions.firstOrNull { it.path == path } ?: versions.firstOrNull()
    if (versions.isEmpty()) {
        EmptyPanel(if (review) "Nicio modificare de verificat" else "Istoric gol",
            if (review) "Scanează proiectul pentru a găsi fișiere noi, modificate sau șterse."
            else "Fișierele sunt salvate automat aici când se schimbă.", if (review) "✓" else "◷")
        return
    }
    Surface(Modifier.fillMaxSize(), shape = CardShape, border = androidx.compose.foundation.BorderStroke(1.dp, Border)) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (review) "Modificări de aprobat" else "Istoricul proiectului", fontWeight = FontWeight.Bold)
                    Text(if (review) "Fișiere de verificat: ${versions.size}" else "Versiuni salvate: ${revisions.size}",
                        color = Muted, fontSize = 11.sp)
                }
                if (review) Button(onClick = onApprove, enabled = idle) { Text("Salvează în istoric") }
            }
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = Border)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Column(Modifier.width(165.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (!review) {
                        Text("Data modificării", fontWeight = FontWeight.SemiBold)
                        LazyColumn(Modifier.weight(0.85f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            items(revisions, key = { it.id }) { batch ->
                                VersionItem(historyDate.format(Instant.ofEpochMilli(batch.time)),
                                    "${batch.files.size} ${if (batch.files.size == 1) "fișier" else "fișiere"}", batch.id == revision?.id) {
                                    revisionId = batch.id
                                }
                            }
                        }
                        HorizontalDivider(color = Border)
                    }
                    Text("Fișiere schimbate", fontWeight = FontWeight.SemiBold)
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        items(versions, key = { it.path }) { item ->
                            VersionItem(item.path, item.kind, item.path == version?.path) { path = item.path }
                        }
                    }
                }
                VerticalDivider(color = Border)
                version?.let { selected ->
                    key(revision?.id, selected) {
                        VersionComparison(database, state.root, selected, state.files.firstOrNull { it.path == selected.path }?.sha, review, idle,
                            Modifier.weight(1f).fillMaxHeight()) { sha, copyLabel -> onRestore(selected, sha, copyLabel) }
                    }
                }
            }
        }
    }
}


@Composable
private fun VersionItem(label: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(7.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 9.dp, vertical = 6.dp)) {
            Text(label, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun VersionComparison(database: Path, root: Path, version: FileVersion, currentSha: String?, review: Boolean, idle: Boolean,
    modifier: Modifier, onRestore: (String, String) -> Unit) {
    val comparison by produceState(Comparison(message = "Se încarcă…"), root, version, review) {
        value = withContext(Dispatchers.IO) {
            try { compare(Workspace(database), root, version, review) }
            catch (e: Exception) { Comparison(message = e.message ?: "Comparația nu este disponibilă.") }
        }
    }
    Surface(modifier, color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(9.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(version.path, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(when (version.kind) {
                "Nou" -> "Fișier adăugat"
                "Șters" -> "Fișier șters"
                else -> "Conținut modificat"
            }, color = Muted)
            if (!review && comparison.message != "Se încarcă…") {
                val after = version.after
                val target = if (after == currentSha) version.before else after ?: version.before
                if (target != null && target != currentSha) {
                    val before = target == version.before
                    RestoreChoice("Revino la o versiune anterioară",
                        if (before) "Readuce conținutul de dinaintea modificării selectate."
                        else "Readuce conținutul salvat la data selectată.",
                        idle && if (before) comparison.oldSaved else comparison.newSaved) {
                        onRestore(target, if (before) "dinaintea modificării" else "salvată la data selectată")
                    }
                }
            }
            var showHashes by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("− Înainte", color = Color(0xFFFFA6B6), fontSize = 12.sp)
                Text("+ După", color = Color(0xFF74E0B7), fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { showHashes = !showHashes }) {
                    Text(if (showHashes) "Ascunde detaliile" else "Detalii tehnice", color = Muted)
                }
            }
            if (showHashes) SelectionContainer {
                Column {
                    Text("Înainte: ${version.before ?: "Fișier absent"}", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    Text("După: ${version.after ?: "Fișier șters"}", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            }
            if (comparison.lines.isNotEmpty()) {
                val added = comparison.lines.count { it.prefix == '+' }
                val removed = comparison.lines.count { it.prefix == '-' }
                Text("Linii adăugate: $added  ·  Linii eliminate: $removed", color = Muted, fontSize = 11.sp)
            }
            HorizontalDivider()
            comparison.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            LazyColumn(Modifier.weight(1f)) {
                items(comparison.lines) { row ->
                    val background = when (row.prefix) {
                        '-' -> Color(0xFF3C2330)
                        '+' -> Color(0xFF19352F)
                        else -> MaterialTheme.colorScheme.surface
                    }
                    Text("${row.prefix} ${row.text}", Modifier.fillMaxWidth().background(background)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                        fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun RestoreChoice(label: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(8.dp),
        color = Background, border = androidx.compose.foundation.BorderStroke(1.dp, Border), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Text(label, color = if (enabled) MaterialTheme.colorScheme.secondary else Muted, fontWeight = FontWeight.SemiBold)
            Text(if (enabled) description else "Copia acestui fișier nu este disponibilă.", color = Muted, fontSize = 11.sp)
        }
    }
}
