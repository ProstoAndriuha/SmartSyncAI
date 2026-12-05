package smartsync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant

@Composable
internal fun InviteMemberDialog(busy: Boolean, link: String, error: String, onClose: () -> Unit, onCopy: (String) -> Unit,
    onLink: (String) -> Unit, onNickname: (String, String) -> Unit) {
    var byUsername by remember { mutableStateOf(false) }
    var nickname by remember { mutableStateOf("") }
    var role by remember { mutableStateOf("editor") }
    AlertDialog(onDismissRequest = { if (!busy) onClose() }, title = { Text("Invită un coleg") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (error.isNotBlank()) Text(error, color = Amber)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!byUsername, { byUsername = false }, { Text("Link") }, enabled = link.isEmpty())
                    FilterChip(byUsername, { byUsername = true }, { Text("Nume de utilizator") }, enabled = link.isEmpty())
                }
                if (link.isNotEmpty()) {
                    Text("Linkul este valabil șapte zile și se folosește o dată.")
                    SelectionContainer { Text(link, color = Violet) }
                } else {
                    if (byUsername) OutlinedTextField(nickname, { nickname = it }, Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text("Numele colegului") })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(role == "editor", { role = "editor" }, { Text("Poate edita") })
                        FilterChip(role == "reader", { role = "reader" }, { Text("Poate citi") })
                    }
                }
            }
        }, confirmButton = {
            Button(enabled = !busy && (!byUsername || nickname.trim().length >= 3 || link.isNotEmpty()), onClick = {
                when {
                    link.isNotEmpty() -> onCopy(link)
                    byUsername -> onNickname(nickname, role)
                    else -> onLink(role)
                }
            }) { Text(if (link.isNotEmpty()) "Copiază linkul" else if (byUsername) "Trimite invitația" else "Creează link") }
        }, dismissButton = { TextButton(onClick = onClose, enabled = !busy) { Text("Închide") } })
}

@Composable
internal fun InviteInbox(items: List<TeamInvitation>, ready: Boolean, answer: (TeamInvitation, Boolean) -> Unit) {
    if (items.isNotEmpty()) Text("Invitații primite", fontWeight = FontWeight.Bold)
    for (invite in items) {
        Surface(Modifier.fillMaxWidth(), shape = CardShape, color = Panel, border = BorderStroke(1.dp, Border)) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(invite.project, fontWeight = FontWeight.Bold)
                    Text("De la " + invite.sender + if (invite.role == "reader") " · Citire" else " · Editare", color = Muted)
                }
                TextButton(onClick = { answer(invite, false) }, enabled = ready) { Text("Refuză") }
                Button(onClick = { answer(invite, true) }, enabled = ready) { Text("Acceptă") }
            }
        }
    }
}

@Composable
internal fun TwoFactorDialog(active: Boolean, secret: String, recovery: List<String>, busy: Boolean, error: String,
    close: () -> Unit, setup: () -> Unit, submit: (String) -> Unit) {
    var code by remember(secret, active) { mutableStateOf("") }
    AlertDialog(onDismissRequest = close, title = { Text("Autentificare în doi pași") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (error.isNotBlank()) Text(error, color = Amber)
            when {
                recovery.isNotEmpty() -> {
                    Text("Păstrează codurile de rezervă. Fiecare poate fi folosit o dată.")
                    SelectionContainer { Text(recovery.joinToString("\n"), color = Violet) }
                }
                active -> {
                    Text("Pentru dezactivare, introdu un cod din aplicația de autentificare sau un cod de rezervă.")
                    OutlinedTextField(code, { code = it }, label = { Text("Cod") }, singleLine = true)
                }
                secret.isNotEmpty() -> {
                    Text("Adaugă cheia în aplicația de autentificare folosind tipul bazat pe timp, apoi introdu codul de 6 cifre.")
                    SelectionContainer { Text(secret, color = Violet) }
                    OutlinedTextField(code, { code = it }, label = { Text("Cod de 6 cifre") }, singleLine = true)
                }
                else -> Text("La conectare vei confirma parola cu un cod din aplicația de autentificare.")
            }
        }
    }, confirmButton = {
        when {
            recovery.isNotEmpty() -> Button(onClick = close) { Text("Am salvat codurile") }
            active || secret.isNotEmpty() -> Button(onClick = { submit(code) }, enabled = !busy && code.trim().length >= 6) {
                Text(if (active) "Dezactivează" else "Activează")
            }
            else -> Button(onClick = setup, enabled = !busy) { Text("Configurează") }
        }
    }, dismissButton = { TextButton(onClick = close, enabled = !busy) { Text("Închide") } })
}

@Composable
internal fun AssistantDialog(busy: Boolean, answer: ProjectAnswer?, error: String, close: () -> Unit, ask: (String) -> Unit) {
    var question by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = close, title = { Text("Întreabă despre proiect") }, text = {
        Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (error.isNotBlank()) Text(error, color = Amber)
            Text("Fragmentele găsite în fișierele partajate sunt analizate prin CloseRouter.", color = Muted)
            OutlinedTextField(question,{ question = it },Modifier.fillMaxWidth(), enabled = !busy,
                label = { Text("Întrebare") },minLines = 2)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            answer?.let {
                SelectionContainer { Text(it.text) }
                if (it.sources.isNotEmpty()) {
                    Text("Fișiere consultate", fontWeight = FontWeight.Bold)
                    it.sources.forEach { path -> Text(path, color = Muted) }
                }
            }
        }
    }, confirmButton = {
        Button(onClick = { ask(question.trim()) }, enabled = !busy && question.isNotBlank() && question.length <= 1500) {
            Text("Întreabă")
        }
    }, dismissButton = { TextButton(onClick = close) { Text("Închide") } })
}

@Composable
internal fun ActivityDialog(items: List<TeamActivity>, clients: List<ClientStatus>, close: () -> Unit) {
    val descriptions = mapOf("publish" to "A publicat", "create" to "A creat proiectul", "joined" to "S-a alăturat",
        "invite_link" to "A creat un link", "invite_nickname" to "A invitat", "invite_declined" to "A refuzat invitația",
        "lock" to "A blocat", "unlock" to "A deblocat", "merge_verified" to "Combinare verificată",
        "merge_review" to "Combinare de verificat", "pdf" to "A convertit în PDF", "assistant" to "A consultat asistentul",
        "edit_start" to "A început editarea", "edit_autosave" to "A rezervat după salvare",
        "repair_preview" to "A cerut o corectare AI", "left" to "A părăsit proiectul",
        "client_status" to "Stare aplicație")
    fun stateLabel(state: String) = mapOf(
        "connecting" to "Conectare", "disconnected" to "Director neconectat", "scanning" to "Verifică directorul", "synchronizing" to "Sincronizează",
        "ready" to "La zi", "conflict" to "Conflict", "blocked" to "Fișiere blocate",
        "network_error" to "Eroare de conexiune", "folder_error" to "Director indisponibil",
        "access_error" to "Acces indisponibil", "sync_error" to "Eroare de sincronizare",
        "unknown" to "Diagnostic necomunicat").getOrDefault(state, state)
    AlertDialog(onDismissRequest = close, title = { Text("Activitate și participanți") }, text = {
        Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            if (clients.isNotEmpty()) {
                Text("Aplicațiile participanților", fontWeight = FontWeight.Bold)
                for (client in clients) {
                    val recent = client.seen > Instant.now().epochSecond - 60
                    Text(client.user, fontWeight = FontWeight.Bold)
                    Text(if (client.version.isBlank()) "Versiune necunoscută. Așteaptă prima raportare."
                        else client.platform + " " + client.version + " · " + stateLabel(client.state),
                        color = if (recent) Green else Muted)
                    if (client.seen > 0) Text("Ultimul contact " +
                        displayDate.format(Instant.ofEpochSecond(client.seen)), color = Muted)
                    HorizontalDivider()
                }
                Text("Jurnalul proiectului", fontWeight = FontWeight.Bold)
            }
            if (items.isEmpty()) Text("Nu există activitate de afișat.")
            for (item in items) {
                Text(item.user + " · " + descriptions.getOrDefault(item.action, item.action) +
                    if (item.detail.isBlank()) "" else " · " + if (item.action == "client_status") {
                        val parts = item.detail.split(' ')
                        parts.dropLast(1).joinToString(" ") + " · " + stateLabel(parts.last())
                    } else item.detail)
                Text(displayDate.format(Instant.ofEpochSecond(item.date)), color=Muted)
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Închide") } })
}
