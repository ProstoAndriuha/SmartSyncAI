package smartsync

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
internal fun CollaborationPage(server: TeamServer, project: TeamProject, membersPage: Boolean, idle: Boolean,
    onChanged: () -> Unit, onError: (String) -> Unit) {
    var members by remember(project.id) { mutableStateOf(emptyList<TeamMember>()) }
    var proposals by remember(project.id) { mutableStateOf(emptyList<MergeProposal>()) }
    var busy by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    var review by remember { mutableStateOf<MergeProposal?>(null) }
    var removal by remember { mutableStateOf<TeamMember?>(null) }
    val scope = rememberCoroutineScope()
    fun act(action: () -> Unit) {
        scope.launch {
            busy=true
            try { withContext(Dispatchers.IO) { action() }; refresh++; onChanged() }
            catch(e: CancellationException) { throw e }
            catch(e: Exception) { onError(e.message ?: "Operația a eșuat.") }
            finally { busy=false }
        }
    }
    LaunchedEffect(server,project.id,membersPage,refresh) {
        while(true) {
            try { withContext(Dispatchers.IO) {
                if(membersPage) server.members(project) to emptyList<MergeProposal>()
                else emptyList<TeamMember>() to server.proposals(project)
            }.let { members=it.first; proposals=it.second } }
            catch(e: CancellationException) { throw e }
            catch(e: Exception) { onError(e.message ?: "Server indisponibil."); break }
            delay(5000)
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text(if(membersPage) "Participanți" else "Decizii AI", style=MaterialTheme.typography.headlineSmall)
        Text(if(membersPage) "Accesul se aplică pe toate dispozitivele contului."
            else "Administratorii și autorii pot accepta sau respinge propunerea. O versiune nouă anulează propunerea veche.",color=Muted)
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(membersPage) members.forEach { member ->
            Surface(color=Panel,shape=CardShape,modifier=Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(member.user + if(member.user==server.member) " · tu" else "",style=MaterialTheme.typography.titleMedium)
                    Text(listOf(member.role,member.platform,member.version).filter(String::isNotBlank).joinToString(" · "),color=Muted)
                    if(project.manages && member.role!="owner" && (project.owner || member.role!="admin")) {
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            for(role in (if(project.owner) listOf("admin","editor","reader") else listOf("editor","reader"))) {
                                TextButton(enabled=idle&&!busy&&member.role!=role,onClick={act { server.changeMember(project,member.user,role) }}) {
                                    Text(when(role){"admin"->"Administrator";"editor"->"Editor";else->"Cititor"})
                                }
                            }
                            TextButton(enabled=idle&&!busy,onClick={removal=member}) { Text("Elimină") }
                        }
                    }
                }
            }
        } else {
            if(proposals.isEmpty()) Text("Nu există propuneri AI. Într-un conflict, apasă «Combină cu AI».",color=Muted)
            proposals.forEach { p ->
                Surface(color=Panel,shape=CardShape,modifier=Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        Text(p.path,style=MaterialTheme.typography.titleMedium)
                        Text("${p.localAuthor} + ${p.remoteAuthor} · ${p.status}",color=Muted)
                        Text(p.explanation)
                        TextButton(onClick={review=p},enabled=!busy) { Text("Vezi propunerea") }
                    }
                }
            }
        }
    }
    removal?.let { m -> AlertDialog(onDismissRequest={removal=null},title={Text("Elimini ${m.user}?")},
        text={Text("Accesul la proiect va fi retras pe toate dispozitivele. Fișierele deja descărcate rămân pe dispozitivele lui.")},
        confirmButton={Button(onClick={removal=null;act {server.changeMember(project,m.user,"remove")}}){Text("Elimină")}},
        dismissButton={TextButton(onClick={removal=null}){Text("Anulează")}}) }
    review?.let { p -> AlertDialog(onDismissRequest={review=null},title={Text(p.path)},
        text={Column(Modifier.heightIn(max=460.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text(p.explanation)
            Text(p.content ?: "AI nu a confirmat o combinare sigură.",fontFamily=FontFamily.Monospace)
            if(!p.canDecide) Text("Propunerea poate fi decisă doar de administrator sau de autorii actuali, cât timp versiunea este actuală.",color=Muted)
        }},confirmButton={if(p.canDecide&&p.result!=null) Button(enabled=idle&&!busy,onClick={review=null;act {server.decideProposal(project,p.id,true)}}){Text("Acceptă")}},
        dismissButton={Row {if(p.canDecide) TextButton(enabled=idle&&!busy,onClick={review=null;act {server.decideProposal(project,p.id,false)}}){Text("Respinge")}
            TextButton(onClick={review=null}){Text("Închide")}}}) }
}
