package smartsync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant

private fun Modifier.submitOnEnter(enabled: Boolean, submit: () -> Unit): Modifier = onPreviewKeyEvent {
    if (it.type == KeyEventType.KeyDown && it.key == Key.Enter && enabled) {
        submit()
        true
    } else false
}

@Composable
private fun Signal(label: String, healthy: Boolean) {
    Text(label, Modifier.background(if (healthy) GreenFill else AmberFill, CardShape)
        .padding(horizontal = 9.dp, vertical = 4.dp), color = if (healthy) Green else Amber,
        fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
}

@Composable
internal fun AccountForm(busy: Boolean, requireOtp: Boolean, onSubmit: (String, String, Boolean, String) -> Unit) {
    var register by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var otp by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    val ready = !busy && username.trim().length >= 3 && password.length >= 8 &&
        (!requireOtp || register || otp.isNotBlank())
    val submit = { onSubmit(username, password, register, if (register) "" else otp) }
    Surface(Modifier.widthIn(max = 460.dp).fillMaxWidth(), shape = CardShape, color = Panel,
        border = BorderStroke(1.dp, Border)) {
        Column(Modifier.padding(24.dp).submitOnEnter(ready, submit), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (register) "Creează un cont" else "Intră în cont", style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Nume de utilizator") }, enabled = !busy)
            OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Parolă") }, visualTransformation = if (showPassword) VisualTransformation.None
                    else PasswordVisualTransformation(), enabled = !busy,
                trailingIcon = { TextButton(onClick = { showPassword = !showPassword }) {
                    Text(if (showPassword) "Ascunde" else "Arată")
                } }, supportingText = if (register) ({ Text("Cel puțin 8 caractere") }) else null)
            if (requireOtp && !register) OutlinedTextField(otp, { otp = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Cod de autentificare sau de rezervă") }, enabled = !busy)
            if (register) Text("Pentru conflicte, fragmentele relevante pot fi analizate de CloseRouter.", color = Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(enabled = ready, onClick = submit) { Text(if (register) "Creează contul" else "Conectează-te") }
                TextButton(enabled = !busy, onClick = { register = !register; showPassword = false }) {
                    Text(if (register) "Am deja cont" else "Creează un cont")
                }
            }
        }
    }
}

@Composable
internal fun TeamProjects(projects: List<TeamProject>, selected: TeamProject?, legacy: Boolean, idle: Boolean,
    inbox: List<TeamInvitation>, mounts: List<ProjectMount>, statuses: Map<String, SyncStatus>,
    onAnswer: (TeamInvitation, Boolean) -> Unit, onCreate: () -> Unit, onJoin: () -> Unit, onLeave: (TeamProject) -> Unit, onDelete: (TeamProject) -> Unit, onSelect: (TeamProject) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Proiecte", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            if (!legacy) {
                SecondaryAction("Folosește o invitație", idle, onJoin)
                Button(enabled = idle, onClick = onCreate) { Text("Proiect nou") }
            }
        }
        InviteInbox(inbox, idle, onAnswer)
        if (projects.isEmpty()) Text("Creează un proiect sau intră într-o echipă cu o invitație.", color = Muted)
        for (project in projects) {
            val folder = mounts.firstOrNull { it.project.id == project.id }?.root
            val status = statuses[project.id]
            val isCurrent = selected?.id == project.id
            val signal = when {
                folder == null -> null
                status?.needsRelink == true -> "Director schimbat"
                !status?.error.isNullOrBlank() -> "În așteptare"
                status?.view?.conflicts?.isNotEmpty() == true -> "Conflict"
                status?.view?.blockedPaths?.isNotEmpty() == true -> "Fișiere blocate"
                status?.lastSuccess != null -> "Conectat"
                else -> "Se conectează"
            }
            Surface(Modifier.fillMaxWidth(), shape = CardShape, color = if (isCurrent) Lavender.copy(alpha = 0.48f) else Panel,
                border = BorderStroke(1.dp, if (isCurrent) Violet.copy(alpha = 0.7f) else Border)) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(36.dp).background(Lavender, CardShape), contentAlignment = Alignment.Center) {
                        Text("▣", color = Violet, fontSize = 19.sp)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(project.name, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f, fill = false),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (signal != null) Signal(signal, signal == "Conectat")
                        }
                        val subtitle = folder?.toString() ?: if (project.editable) "Directorul proiectului se creează automat." else "Acces de citire."
                        Text(subtitle, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val label = when {
                        status?.needsRelink == true -> "Reconectează"
                        folder == null -> "Alege directorul"
                        else -> "Deschide"
                    }
                    SecondaryAction(if (folder == null && !project.owner) "Conectează" else label, idle) { onSelect(project) }
                    if (project.owner) TextButton(enabled = idle, onClick = { onDelete(project) }) { Text("Șterge", color = Amber) }
                    TextButton(enabled = idle, onClick = { onLeave(project) }) {
                        Text(if (project.owner) "Deconectează" else "Părăsește")
                    }
                }
            }
        }
    }
}

@Composable
internal fun ProjectDialog(join: Boolean, prefill: String = "", onClose: () -> Unit, onSubmit: (String) -> Unit) {
    var value by remember(prefill) { mutableStateOf(prefill) }
    AlertDialog(onDismissRequest = onClose, title = { Text(if (join) "Alătură-te echipei" else "Proiect nou") },
        text = {
            OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth().submitOnEnter(value.isNotBlank()) { onSubmit(value.trim()) }, singleLine = true,
                label = { Text(if (join) "Link sau cod de invitație" else "Numele proiectului") })
        }, confirmButton = {
            Button(enabled = value.isNotBlank(), onClick = { onSubmit(value.trim()) }) {
                Text(if (join) "Alătură-te" else "Creează")
            }
        }, dismissButton = { TextButton(onClick = onClose) { Text("Anulează") } })
}

@Composable
internal fun AutomaticSyncPage(state: WorkspaceState, project: TeamProject, view: SyncView?, syncing: Boolean,
    lastSuccess: Instant?, connectionError: String, idle: Boolean, onOpen: () -> Unit,
    inboxCount: Int, onInbox: () -> Unit, onReview: () -> Unit, onAutomatic: (Boolean) -> Unit,
    onAsk: () -> Unit, onActivity: () -> Unit,
    onInvite: () -> Unit, onDelete: () -> Unit, canDelete: Boolean, onConflict: (TeamConflict) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(Modifier.fillMaxWidth(), shape = CardShape, color = Panel, border = BorderStroke(1.dp, Border)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(project.name, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                val status = when {
                    connectionError.isNotEmpty() -> "Așteaptă reconectarea"
                    view?.conflicts?.isNotEmpty() == true -> "Ai conflicte de rezolvat"
                    view?.blockedPaths?.isNotEmpty() == true -> "Sincronizare parțială"
                    state.pending.isNotEmpty() && !state.automatic -> "Modificări de aprobat"
                    view == null -> "Se pregătește sincronizarea…"
                    syncing && (view.outgoing.isNotEmpty() || view.incoming.isNotEmpty()) -> "Se sincronizează…"
                    !project.editable && view.outgoing.isNotEmpty() -> "Modificări locale"
                    view.locks.any { it.path in view.outgoing } -> "Așteaptă deblocarea"
                    view.outgoing.isNotEmpty() || view.incoming.isNotEmpty() -> "Modificări în așteptare"
                    else -> "La zi"
                }
                Signal(status, status == "La zi" || status == "Se sincronizează…")
                Text(state.root.toString(), color = Muted)
                if (lastSuccess != null) Text("Verificat la ${displayDate.format(lastSuccess)}", color = Muted)
                if (connectionError.isNotEmpty()) Text(connectionError, color = Muted)
                if (view != null) Text("${state.files.size} fișiere locale · versiune comună #${view.manifest.revision}", color = Muted)
                if (view != null && view.manifest.files.isEmpty() && state.files.isEmpty()) {
                    Text("Proiectul partajat este gol. Fișierele apar aici după ce un coleg le salvează în directorul proiectului.", color = Muted)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onOpen) { Text("Deschide folderul") }
                    if (project.owner) SecondaryAction("Invită un coleg", idle, onInvite)
                    if (inboxCount > 0) SecondaryAction("Invitații ($inboxCount)", idle, onInbox)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onAsk, enabled = idle) { Text("Întreabă despre proiect") }
                    TextButton(onClick = onActivity, enabled = idle) { Text("Activitate") }
                    if (project.owner) TextButton(onClick = onDelete, enabled = canDelete) { Text("Șterge proiectul", color = Amber) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (project.editable) {
                        Switch(checked = state.automatic, onCheckedChange = onAutomatic, enabled = idle)
                        Text("Publicare automată")
                    }
                    if (state.pending.isNotEmpty()) TextButton(onClick = onReview, enabled = idle) {
                        Text("Verifică " + state.pending.size + " modificări")
                    }
                }
                if (view?.locks?.isNotEmpty() == true) Text(
                    "Fișiere blocate: " + view.locks.joinToString { it.path + " · " + it.owner }, color = Muted)
            }
        }
        for ((path, reason) in view?.blockedPaths.orEmpty()) {
            Surface(Modifier.fillMaxWidth(), shape = CardShape, color = AmberFill) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(path, fontWeight = FontWeight.Bold)
                    Text(reason, color = Muted)
                }
            }
        }
        for (conflict in view?.conflicts.orEmpty()) {
            Surface(Modifier.fillMaxWidth(), shape = CardShape, color = Lavender) {
                Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(conflict.path, fontWeight = FontWeight.Bold)
                        Text("Ambele versiuni sunt păstrate. Alege ce rămâne în proiect.", color = Muted)
                    }
                    SecondaryAction("Rezolvă", idle) { onConflict(conflict) }
                }
            }
        }
    }
}

@Composable
internal fun ResolveDialog(conflict: TeamConflict, content: ConflictText?, editable: Boolean, busy: Boolean,
    status: String, onClose: () -> Unit, onSuggest: () -> Unit, onResolve: (ConflictChoice, String) -> Unit) {
    var tab by remember(conflict) { mutableStateOf(1) }
    var merged by remember(conflict, content) { mutableStateOf((content?.draft ?: content?.local).orEmpty()) }
    AlertDialog(onDismissRequest = { if (!busy) onClose() }, title = { Text("Conflict · ${conflict.path}") }, text = {
        Column(Modifier.heightIn(max = 410.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (content != null) {
                if (content.explanation.isNotBlank()) Text(content.explanation, color = Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("Bază", "Al tău", "Al echipei").forEachIndexed { index, label ->
                        FilterChip(tab == index, { tab = index }, { Text(label) })
                    }
                }
                Text(listOf(content.base, content.local, content.remote)[tab].take(6000).ifEmpty { "(fișier gol)" },
                    color = Ink, fontFamily = FontFamily.Monospace)
                if (editable && conflict.base != null && conflict.local != null && conflict.remote != null) {
                    TextButton(onClick = onSuggest, enabled = !busy) { Text("Propune combinarea cu AI") }
                }
                if (editable) OutlinedTextField(merged, { merged = it }, Modifier.fillMaxWidth().height(130.dp),
                    label = { Text(if (content.draft != null) "Propunere de combinare" else "Varianta finală, editabilă") })
            } else if (busy) Text("Se încarcă versiunile…", color = Muted)
            if (status.isNotBlank()) Text(status, color = Amber)
        }
    }, confirmButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(enabled = !busy, onClick = { onResolve(ConflictChoice.SERVER, "") }) { Text("Păstrează al echipei") }
            if (editable) {
                TextButton(enabled = !busy, onClick = { onResolve(ConflictChoice.LOCAL, "") }) { Text("Păstrează al tău") }
                if (content != null) TextButton(enabled = !busy, onClick = { onResolve(ConflictChoice.MERGED, merged) }) {
                    Text("Salvează combinarea")
                }
            }
        }
    }, dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Închide") } })
}
