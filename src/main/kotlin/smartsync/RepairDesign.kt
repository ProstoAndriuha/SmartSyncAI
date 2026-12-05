package smartsync

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

@Composable
internal fun RepairDialog(source: RepairSource, suggestion: RepairSuggestion?, busy: Boolean, status: String,
    onAnalyze: (String) -> Unit, onApply: (String) -> Unit, onClose: () -> Unit) {
    var instruction by remember(source.path, source.sha) { mutableStateOf("") }
    val after = suggestion?.content
    val diff = remember(source.text, after) {
        val original = source.text.split('\n')
        val changed = after?.split('\n')
        if (changed == null || maxOf(original.size, changed.size) > 350) null
        else lineDiff(original, changed)
    }
    AlertDialog(onDismissRequest = { if (!busy) onClose() }, title = { Text("Corectează cu AI · " + source.path.substringAfterLast('/')) },
        text = {
            Column(Modifier.widthIn(min = 380.dp).heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (suggestion == null) {
                    Text("CloseRouter analizează fișierul ales. Poți verifica propunerea înainte de salvare.", color = Muted)
                    OutlinedTextField(instruction, { if (it.length <= 600) instruction = it }, Modifier.fillMaxWidth(),
                        label = { Text("Ce trebuie corectat? (opțional)") }, enabled = !busy, minLines = 2, maxLines = 3)
                } else {
                    Text(suggestion.explanation)
                    if (after != null) {
                        if (diff == null) Text("Propunere pentru fișierul complet", color = Muted)
                        SelectionContainer {
                            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 315.dp).background(Background, CardShape)
                                .padding(8.dp)) {
                                if (diff != null) items(diff) { line ->
                                    val tone = if (line.prefix == '+') Green else if (line.prefix == '-') Amber else Muted
                                    Text(line.prefix + " " + line.text, color = tone, fontFamily = FontFamily.Monospace)
                                } else items(after.lines()) { line -> Text(line, fontFamily = FontFamily.Monospace) }
                            }
                        }
                    }
                }
                if (status.isNotBlank()) Text(status, color = Amber)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            when {
                after != null -> Button(onClick = { onApply(after) }, enabled = !busy) { Text("Aplică propunerea") }
                suggestion == null -> Button(onClick = { onAnalyze(instruction) }, enabled = !busy) { Text("Analizează") }
                else -> TextButton(onClick = onClose, enabled = !busy) { Text("Închide") }
            }
        }, dismissButton = {
            if (suggestion == null || after != null) TextButton(onClick = onClose, enabled = !busy) { Text("Anulează") }
        })
}
