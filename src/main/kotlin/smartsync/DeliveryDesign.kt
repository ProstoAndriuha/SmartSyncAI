package smartsync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragData
import androidx.compose.ui.draganddrop.dragData
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.net.URI
import java.nio.file.Path
import java.time.Instant

@Composable
internal fun DeliveryPage(file: Path?, receipt: FileDelivery?, sent: List<FileDelivery>, busy: Boolean, onChoose: () -> Unit,
    onFileDropped: (Path?) -> Unit, onSend: (Boolean) -> Unit, onOpen: (FileDelivery) -> Unit,
    onCopy: (String) -> Unit, onRevoke: (String) -> Unit, onReceive: () -> Unit) {
    var pdf by remember(file) { mutableStateOf(false) }
    var revoke by remember(receipt?.code) { mutableStateOf(false) }
    val name = file?.fileName?.toString()
    val canConvert = name?.endsWith(".docx", ignoreCase = true) == true
    if (revoke && receipt != null) {
        AlertDialog(onDismissRequest = { revoke = false }, title = { Text("Dezactivezi linkul?") },
            text = { Text("Destinatarii nu vor mai putea descărca fișierul.") },
            confirmButton = { Button(onClick = { revoke = false; onRevoke(receipt.code) }) { Text("Dezactivează") } },
            dismissButton = { TextButton(onClick = { revoke = false }) { Text("Anulează") } })
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Trimite fișiere", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            SecondaryAction("Descarcă după cod", !busy, onReceive)
        }
        DeliveryDropArea(name, busy, onChoose, onFileDropped)
        if (name != null) {
            Surface(Modifier.fillMaxWidth(), shape = CardShape, color = Panel, border = BorderStroke(1.dp, Border)) {
                Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (canConvert) {
                        FilterChip(!pdf, { pdf = false }, { Text("Original DOCX") }, enabled = !busy)
                        FilterChip(pdf, { pdf = true }, { Text("PDF") }, enabled = !busy)
                    }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { onSend(canConvert && pdf) }, enabled = !busy) {
                        Text(if (busy) "Se pregătește…" else if (pdf) "Convertește și creează link" else "Creează link și cod")
                    }
                }
            }
        }
        if (receipt != null) {
            val active = receipt.expires > Instant.now().epochSecond
            Surface(Modifier.fillMaxWidth(), shape = CardShape, color = Panel,
                border = BorderStroke(1.dp, if (active) Green.copy(alpha = 0.55f) else Border)) {
                Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(receipt.name, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(formatBytes(receipt.bytes) + " · Expiră la " + displayDate.format(Instant.ofEpochSecond(receipt.expires)),
                                color = Muted)
                        }
                        Text(if (active) "Link activ" else "Expirat", color = if (active) Green else Amber)
                    }
                    if (active) {
                        SelectionContainer { Text(receipt.link, color = Violet) }
                        SelectionContainer {
                            Text(receipt.formattedCode, Modifier.background(Chrome, CardShape).padding(horizontal = 12.dp, vertical = 7.dp),
                                fontFamily = FontFamily.Monospace, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onCopy(receipt.link) }, enabled = active) { Text("Copiază linkul") }
                        SecondaryAction("Copiază codul", active) { onCopy(receipt.formattedCode) }
                        TextButton(onClick = { revoke = true }, enabled = !busy && active) { Text("Dezactivează") }
                    }
                }
            }
        }
        val recent = sent.filter { it.code != receipt?.code && it.expires > Instant.now().epochSecond }
        if (recent.isNotEmpty()) {
            Text("Linkuri recente", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Surface(Modifier.fillMaxWidth(), color = Panel, shape = CardShape, border = BorderStroke(1.dp, Border)) {
                Column {
                    for ((index, item) in recent.withIndex()) {
                        if (index > 0) HorizontalDivider(color = Border)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("Expiră la " + displayDate.format(Instant.ofEpochSecond(item.expires)), color = Muted)
                            }
                            TextButton(onClick = { onOpen(item) }) { Text("Deschide") }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun DeliveryDropArea(name: String?, busy: Boolean, choose: () -> Unit, onDrop: (Path?) -> Unit) {
    var highlighted by remember { mutableStateOf(false) }
    val currentDrop by rememberUpdatedState(onDrop)
    val target = remember {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { highlighted = true }
            override fun onExited(event: DragAndDropEvent) { highlighted = false }
            override fun onEnded(event: DragAndDropEvent) { highlighted = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                highlighted = false
                val files = runCatching { (event.dragData() as? DragData.FilesList)?.readFiles() }
                    .getOrNull() ?: return false
                val path = files.singleOrNull()?.let { value ->
                    runCatching { if (value.startsWith("file:")) Path.of(URI(value)) else Path.of(value) }.getOrNull()
                }
                currentDrop(path)
                return path != null
            }
        }
    }
    val outline = if (highlighted) Violet else Border
    Column(Modifier.fillMaxWidth().background(if (highlighted) Lavender else Panel, CardShape)
        .drawBehind {
            val stroke = 1.5.dp.toPx()
            drawRoundRect(outline, Offset(stroke / 2, stroke / 2), Size(size.width - stroke, size.height - stroke),
                CornerRadius(12.dp.toPx()), style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(
                    floatArrayOf(6.dp.toPx(), 5.dp.toPx()))))
        }
        .dragAndDropTarget(shouldStartDragAndDrop = { !busy && runCatching { it.dragData() is DragData.FilesList }.getOrDefault(false) }, target = target)
        .padding(horizontal = 22.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Box(Modifier.size(39.dp).background(Lavender, CardShape), contentAlignment = Alignment.Center) {
            Text(if (name == null) "↑" else "▤", color = Violet, fontSize = 22.sp)
        }
        Text(name ?: "Trage fișierul aici", fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (name == null) Text("Până la 16 MiB. Pentru DOCX poți alege PDF.", color = Muted)
        SecondaryAction(if (name == null) "Alege fișierul" else "Schimbă fișierul", !busy, choose)
    }
}
