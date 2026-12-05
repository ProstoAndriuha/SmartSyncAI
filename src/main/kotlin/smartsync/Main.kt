package smartsync

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.*
import java.awt.Dimension
import java.awt.Desktop as OsDesktop
import java.awt.datatransfer.StringSelection
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.Locale
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

internal enum class Page(val label: String, val icon: String) {
    HOME("Prezentare generală", "▦"), FILES("Fișierele mele", "▤"), SHARED("Partajate", "♧"),
    SYNC("Sincronizare", "⟳"), HISTORY("Istoric fișiere", "◷"), REVIEW("Modificări", "⑂"),
    MEMBERS("Participanți", "♧"), MERGES("Decizii AI", "✦"), ASSISTANT("Asistent AI", "✦"), SETTINGS("Setări", "⚙"), DELIVERY("Trimite fișiere", "↗")
}

internal enum class FileFilter(val label: String, val kind: String? = null) {
    ALL("Toate"), CHANGES("Modificări"), NEW("Noi", "Nou"), UPDATED("Modificate", "Modificat"), DELETED("Șterse", "Șters")
}

internal data class FileRow(val path: String, val file: Entry? = null, val change: String? = null, val folder: Boolean = false)
internal data class Preview(val text: String, val truncated: Boolean = false, val available: Boolean = false)

fun main(args: Array<String>) {
    if ("--smoke" in args) return smoke()
    if ("--team-smoke" in args) return teamSmoke()
    if ("--version" in args) { println(APP_VERSION); return }
    val database = System.getenv("SMARTSYNC_WORKSPACE_DB")?.let(Path::of)
        ?: Path.of(System.getProperty("user.home"), ".smartsync-test", "workspace.sqlite")
    val access = System.getenv("SMARTSYNC_ACCESS_FILE")?.let(Path::of)
    val incoming = args.firstOrNull { it.startsWith("smartsync://") || it.startsWith("https://") }
    val folder = args.firstOrNull { !it.startsWith("--") && it != incoming }?.let(Path::of)
    val background = "--background" in args
    val title = System.getenv("SMARTSYNC_WINDOW_NAME")?.let { "SmartSync AI · $it" } ?: "SmartSync AI · Local"
    run {
        val instance = RunningApp.acquire(database, background, incoming) ?: return
        instance.use {
            application(exitProcessOnExit = false) {
                val frame = rememberWindowState(width = 1030.dp, height = 730.dp, isMinimized = background)
                var linked by remember { mutableStateOf(background) }
                var link by remember { mutableStateOf(incoming) }
                Window(onCloseRequest = { if (linked) frame.isMinimized = true else exitApplication() }, title = title, state = frame) {
                    SideEffect { window.minimumSize = Dimension(770, 590) }
                    LaunchedEffect(instance) {
                        var seen = instance.focusTime()
                        while (true) {
                            delay(800)
                            val request = instance.focusTime()
                            if (request != seen) {
                                seen = request
                                request.substringAfter('\n', "").takeIf(String::isNotBlank)?.let { link = it }
                                frame.isMinimized = false
                                window.toFront()
                            }
                        }
                    }
                    MaterialTheme(colorScheme = smartSyncColors, typography = smartSyncTypography) {
                        Surface(color = Background, contentColor = Ink) {
                            Desktop(database, folder, access, window, link, { link = null }, { linked = it },
                                onExit = ::exitApplication)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Desktop(database: Path, initialFolder: Path?, accessFile: Path?, owner: java.awt.Window,
    externalLink: String?, onLinkRead: () -> Unit, onLinked: (Boolean) -> Unit, onExit: () -> Unit) {
    var state by remember { mutableStateOf<WorkspaceState?>(null) }
    var history by remember { mutableStateOf<List<Revision>>(emptyList()) }
    var server by remember { mutableStateOf<TeamServer?>(null) }
    var projects by remember { mutableStateOf<List<TeamProject>>(emptyList()) }
    var project by remember { mutableStateOf<TeamProject?>(null) }
    var mounts by remember { mutableStateOf<List<ProjectMount>>(emptyList()) }
    val statuses = remember { mutableStateMapOf<String, SyncStatus>() }
    val lockStatuses = remember { mutableStateMapOf<String, LocalLockStatus>() }
    var error by remember { mutableStateOf("") }
    var work by remember { mutableStateOf(false) }
    var deliveryFile by remember { mutableStateOf<Path?>(null) }
    var deliveryReceipt by remember { mutableStateOf<FileDelivery?>(null) }
    var sentFiles by remember { mutableStateOf<List<FileDelivery>>(emptyList()) }
    var choosing by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(Page.SHARED) }
    var directory by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<String?>(null) }
    var projectDialog by remember { mutableStateOf<Boolean?>(null) }
    var invite by remember { mutableStateOf("") }
    var showingInvite by remember { mutableStateOf(false) }
    var invitationPrefill by remember { mutableStateOf("") }
    var inbox by remember { mutableStateOf<List<TeamInvitation>>(emptyList()) }
    var message by remember { mutableStateOf("") }
    var otpRequested by remember { mutableStateOf(false) }
    var otpActive by remember { mutableStateOf<Boolean?>(null) }
    var otpSecret by remember { mutableStateOf("") }
    var recovery by remember { mutableStateOf<List<String>>(emptyList()) }
    var activity by remember { mutableStateOf<List<TeamActivity>?>(null) }
    var clientStatuses by remember { mutableStateOf<List<ClientStatus>>(emptyList()) }
    var assistant by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf<ProjectAnswer?>(null) }
    var conflict by remember { mutableStateOf<TeamConflict?>(null) }
    var conflictText by remember { mutableStateOf<ConflictText?>(null) }
    var conflictStatus by remember { mutableStateOf("") }
    val promptedConflicts = remember { mutableStateMapOf<String, TeamConflict>() }
    var repairSource by remember { mutableStateOf<RepairSource?>(null) }
    var repairSuggestion by remember { mutableStateOf<RepairSuggestion?>(null) }
    var repairStatus by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf<Confirmation?>(null) }
    var rescan by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val session = database.resolveSibling(database.fileName.toString() + ".session")
    val endpoint = System.getenv("SMARTSYNC_ENDPOINT") ?: DEFAULT_ENDPOINT
    val selectedStatus = project?.let { statuses[it.id] } ?: SyncStatus()
    val idle = !work && !selectedStatus.running && !choosing

    fun copy(text: String, feedback: Boolean = true) {
        scope.launch {
            try {
                clipboard.setClipEntry(ClipEntry(StringSelection(text)))
                if (feedback) message = "Copiat."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Copierea în clipboard nu a reușit." }
        }
    }

    fun <T> perform(action: () -> T, failed: ((String) -> Unit)? = null, done: (T) -> Unit) {
        if (work) return
        work = true
        error = ""
        scope.launch {
            try {
                done(withContext(Dispatchers.IO) { action() })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is TeamRequestException && e.status == 428) otpRequested = true
                val explanation = e.message ?: "Operația nu a reușit."
                if (failed == null) error = explanation else failed(explanation)
            } finally {
                work = false
            }
        }
    }

    fun openConflict(active: TeamConflict) {
        val connection = server ?: return
        val team = project ?: return
        val current = state ?: return
        if (work) return
        conflict = active
        conflictText = null
        conflictStatus = ""
        promptedConflicts[team.id + ":" + active.path] = active
        perform({ TeamSync(Workspace(database), connection, team).conflictText(current, active) },
            failed = { conflictStatus = "Versiunile complete sunt păstrate. $it" }) { conflictText = it }
    }

    fun showProject(team: TeamProject) {
        project = team
        activity = null
        clientStatuses = emptyList()
        directory = ""
        search = ""
        selected = null
        page = Page.SYNC
        onLinked(true)
    }

    fun attach(folder: Path, team: TeamProject, create: Boolean = false) {
        val connection = server ?: return
        perform({
            val workspace = Workspace(database)
            if (create) Files.createDirectories(folder)
            val root = folder.toRealPath()
            val local = workspace.inspect(root, mode = if (accessFile == null) workspace.automaticMode(root) ?: true else true)
            workspace.linkProject(root, connection.accountIdentity, team)
            ProjectRootIdentity(database, connection.accountIdentity, root)
                .reconnect(workspace, connection.endpoint + "|" + team.id)
            val attempt = runCatching { TeamSync(workspace, connection, team).synchronize(local).first }
            val current = attempt.getOrDefault(local)
            Triple(current, workspace.history(current.root), workspace.linkedProjects(connection.accountIdentity)) to
                attempt.exceptionOrNull()?.message
        }) { (loaded, syncError) ->
            val (local, revisions, linked) = loaded
            error = syncError.orEmpty()
            mounts = linked
            state = local
            history = revisions
            statuses.remove(team.id)
            showProject(team)
        }
    }

    fun deleteProject(deleting: TeamProject) {
        val connection = server ?: return
                            confirmation = Confirmation("Ștergi proiectul pentru toți?",
                                "Proiectul „" + deleting.name + "”, fișierele comune, istoricul și invitațiile vor fi șterse de pe server. Copiile locale rămân pe calculatoare.",
                                "Șterge definitiv") {
                                perform({
                                    connection.deleteProject(deleting)
                                    Workspace(database).unlinkProject(connection.accountIdentity, deleting)
                                    connection.projects()
                                }) { available ->
                                    projects = available
                                    mounts = mounts.filterNot { it.project.id == deleting.id }
                                    statuses.remove(deleting.id)
                                    lockStatuses.remove(deleting.id)
                                    if (project?.id == deleting.id) {
                                        project = null
                                        state = null
                                        history = emptyList()
                                    }
                                    activity = null
                                    page = Page.SHARED
                                    onLinked(mounts.isNotEmpty())
                                    message = "Proiectul a fost șters pentru toți participanții."
                                }
                            }
    }

    fun chooseFolder(team: TeamProject) {
        if (choosing) return
        choosing = true
        SwingUtilities.invokeLater {
            try {
                val chooser = JFileChooser(state?.root?.parent?.toFile()).apply {
                    dialogTitle = "Alege directorul pentru " + team.name
                    fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                    isAcceptAllFileFilterUsed = false
                }
                val result = if (chooser.showOpenDialog(owner) == JFileChooser.APPROVE_OPTION)
                    chooser.selectedFile.toPath() else null
                scope.launch {
                    choosing = false
                    if (result != null) attach(result, team)
                }
            } catch (e: Exception) {
                scope.launch {
                    choosing = false
                    error = e.message ?: "Directorul nu poate fi ales."
                }
            }
        }
    }

    fun selectProject(team: TeamProject) {
        val saved = mounts.firstOrNull { it.project.id == team.id }
        if (saved == null && !team.owner) {
            val folder = invitationFolder(team, server?.member.orEmpty())
            attach(folder, team, create = true)
        } else if (saved == null || statuses[team.id]?.needsRelink == true) {
            chooseFolder(team)
        } else if (project?.id == team.id && state?.root == saved.root && Files.isDirectory(saved.root)) {
            page = Page.SYNC
        } else if (Files.isDirectory(saved.root)) {
            perform({
                val workspace = Workspace(database)
                val current = workspace.inspect(saved.root)
                current to workspace.history(current.root)
            }) { (current, revisions) ->
                state = current
                history = revisions
                showProject(mounts.firstOrNull { it.project.id == team.id }?.project ?: saved.project)
            }
        } else {
            error = "Directorul salvat nu este disponibil. Poți reconecta discul sau alege alt director."
            chooseFolder(team)
        }
    }

    fun loadWorkspace(connection: TeamServer?): Startup {
        val workspace = Workspace(database)
        val saved = connection?.let { workspace.linkedProjects(it.accountIdentity) }.orEmpty()
        val root = initialFolder?.takeIf { Files.isDirectory(it) } ?: saved.firstOrNull { Files.isDirectory(it.root) }?.root
        val local = root?.let { workspace.inspect(it, mode = workspace.automaticMode(it.toRealPath()) ?: true) }
        val binding = local?.let { current -> saved.firstOrNull { it.root == current.root }?.project }
        return Startup(local, local?.let { workspace.history(it.root) }.orEmpty(), connection, binding, saved)
    }

    fun chooseDeliveryFile() {
        if (choosing) return
        choosing = true
        SwingUtilities.invokeLater {
            try {
                val chooser = JFileChooser(deliveryFile?.parent?.toFile() ?: state?.root?.toFile()).apply {
                    dialogTitle = "Alege fișierul de trimis"
                    fileSelectionMode = JFileChooser.FILES_ONLY
                }
                val file = if (chooser.showOpenDialog(owner) == JFileChooser.APPROVE_OPTION)
                    chooser.selectedFile.toPath() else null
                scope.launch {
                    choosing = false
                    if (file != null) deliveryFile = file
                }
            } catch (e: Exception) {
                scope.launch { choosing = false; error = e.message ?: "Fișierul nu poate fi ales." }
            }
        }
    }

    fun openFolder(root: Path) = perform({ OsDesktop.getDesktop().open(root.toFile()) }) {}

    fun editFile(workspace: WorkspaceState, team: TeamProject, entry: Entry, existing: TeamLock?) {
        val connection = server ?: return
        perform({
            val store = Workspace(database)
            val file = store.workingFile(workspace.root, entry.path)
            var offline = false
            val acquired = try {
                TeamSync(store, connection, team).openForEdit(workspace.root, entry)
            } catch (e: java.io.IOException) {
                offline = true
                null
            } catch (e: TeamRequestException) {
                if (e.status !in 500..599) throw e
                offline = true
                null
            }
            try {
                launchEditor(file)
            } catch (failure: Exception) {
                if (acquired?.kind == "edit" && existing?.kind != "edit") {
                    runCatching { connection.finishEdit(team, entry.path) }
                }
                throw failure
            }
            when {
                offline -> "Editor deschis local. Blocarea este disponibilă când revine conexiunea."
                acquired != null -> "Fișier rezervat pentru tine până la " + displayDate.format(Instant.ofEpochSecond(acquired.expires)) + "."
                else -> "Fișier deschis în editor."
            }
        }) {
            message = it
            rescan++
        }
    }

    fun clearConnection() {
        server = null
        projects = emptyList()
        inbox = emptyList()
        otpRequested = false
        project = null
        state = null
        history = emptyList()
        mounts = emptyList()
        statuses.clear()
        lockStatuses.clear()
        deliveryFile = null
        repairSource = null
        repairSuggestion = null
        deliveryReceipt = null
        sentFiles = emptyList()
        page = Page.SHARED
        onLinked(false)
    }

    LaunchedEffect(server) {
        val owner = server ?: return@LaunchedEffect
        sentFiles = withContext(Dispatchers.IO) {
            runCatching { DeliveryHistory(database, owner.accountIdentity).active() }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(externalLink, server) {
        val raw = externalLink ?: return@LaunchedEffect
        val code = inviteCode(raw, endpoint)
        if (code == null) {
            error = "Invitație nevalidă."
            onLinkRead()
        } else if (server != null && accessFile == null) {
            invitationPrefill = code
            projectDialog = true
            page = Page.SHARED
            onLinkRead()
        } else if (server == null) message = "Intră în cont pentru a accepta invitația."
    }

    LaunchedEffect(server, page) {
        val active = server ?: return@LaunchedEffect
        if (accessFile != null) return@LaunchedEffect
        while (true) {
            try {
                val refreshed = withContext(Dispatchers.IO) { active.inbox() to active.projects() }
                inbox = refreshed.first
                projects = refreshed.second
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { }
            delay(8000)
        }
    }

    LaunchedEffect(initialFolder, accessFile) {
        perform({
            val file = accessFile ?: session
            val connection = if (Files.isRegularFile(file)) {
                val lines = Files.readAllLines(file)
                TeamServer(lines[0], lines[1])
            } else null
            loadWorkspace(connection)
        }) {
            state = it.state
            history = it.history
            server = it.server
            mounts = it.mounts
            onLinked(mounts.isNotEmpty())
            it.project?.let(::showProject)
        }
    }

    LaunchedEffect(server, page) {
        val connection = server ?: return@LaunchedEffect
        if (page != Page.SHARED && projects.isNotEmpty()) return@LaunchedEffect
        try {
            val available = withContext(Dispatchers.IO) { connection.projects() }
            projects = available
            val folder = state?.root
            if (accessFile != null && project == null && folder != null && available.size == 1) {
                while (work) delay(75)
                attach(folder, available.single())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is TeamRequestException && e.status == 401 && accessFile == null) {
                withContext(Dispatchers.IO) { Files.deleteIfExists(session) }
                clearConnection()
            }
            if (page == Page.SHARED) error = e.message ?: "Serverul nu răspunde."
        }
    }

    LaunchedEffect(server, projects, mounts) {
        val active = server ?: return@LaunchedEffect
        val unmounted = projects.filter { team -> mounts.none { it.project.id == team.id } }
        if (unmounted.isEmpty()) return@LaunchedEffect
        while (true) {
            withContext(Dispatchers.IO) {
                for (team in unmounted) runCatching { active.reportStatus(team, "disconnected") }
            }
            delay(20_000)
        }
    }

    val current = state
    val connection = server
    val team = project
    val view = selectedStatus.view
    LaunchedEffect(view?.conflicts, team?.id, work, choosing, confirmation, assistant, repairSource,
        projectDialog, showingInvite, otpActive, activity != null) {
        if (team == null || work || choosing || confirmation != null || assistant || repairSource != null ||
            projectDialog != null || showingInvite || otpActive != null || activity != null || conflict != null) return@LaunchedEffect
        val active = view?.conflicts?.firstOrNull { promptedConflicts[team.id + ":" + it.path] != it }
        if (active != null) openConflict(active)
    }
    if (connection != null) {
        for (mount in mounts) key(connection, mount.project.id, mount.root) {
            LaunchedEffect(connection, mount.root, mount.project.id) {
                fun stillMounted(): Boolean =
                    server == connection && mounts.any { it.project.id == mount.project.id && it.root == mount.root }

                monitorProject(database, mount, connection,
                    isPaused = {
                        project?.id == mount.project.id &&
                            (conflict != null || confirmation != null || work && page !in setOf(Page.DELIVERY, Page.SHARED))
                    },
                    refreshRequest = { if (project?.id == mount.project.id) rescan else 0 },
                    onStatus = { status, snapshot ->
                        if (stillMounted()) {
                            statuses[mount.project.id] = status
                            if (snapshot != null && project?.id == mount.project.id && state?.root == mount.root) {
                                state = snapshot.local
                                history = snapshot.history
                            }
                        }
                    },
                    onLocks = { observed ->
                        if (stillMounted()) lockStatuses[mount.project.id] = observed
                    },
                    onExpired = { expired ->
                        if (accessFile == null && server == connection) {
                            withContext(Dispatchers.IO) { Files.deleteIfExists(session) }
                            clearConnection()
                            error = expired
                            true
                        } else false
                    },
                    onMembership = { latest ->
                        if (stillMounted()) {
                            mounts = mounts.map { if (it.project.id == latest.id) it.copy(project = latest) else it }
                            projects = projects.map { if (it.id == latest.id) latest else it }
                            if (project?.id == latest.id) {
                                if (project?.editable == true && !latest.editable) {
                                    repairSource = null
                                    repairSuggestion = null
                                    message = "Accesul la proiect este acum doar pentru citire."
                                }
                                project = latest
                                if (!latest.manages) {
                                    showingInvite = false
                                    invite = ""
                                    clientStatuses = emptyList()
                                }
                            }
                        }
                    },
                    onUnavailable = {
                        if (stillMounted()) {
                            mounts = mounts.filterNot { it.project.id == mount.project.id }
                            projects = projects.filterNot { it.id == mount.project.id }
                            statuses.remove(mount.project.id)
                            lockStatuses.remove(mount.project.id)
                            if (project?.id == mount.project.id) {
                                project = null
                                state = null
                                history = emptyList()
                                activity = null
                                clientStatuses = emptyList()
                                assistant = false
                                answer = null
                                showingInvite = false
                                invite = ""
                                conflict = null
                                conflictText = null
                                repairSource = null
                                repairSuggestion = null
                                confirmation = null
                                page = Page.SHARED
                            }
                            onLinked(mounts.isNotEmpty())
                            message = "Proiectul a fost șters sau accesul a fost retras. Fișierele locale se păstrează."
                        }
                    })
            }
        }
    }

    projectDialog?.let { join ->
        ProjectDialog(join, if (join) invitationPrefill else "", {
            projectDialog = null
            invitationPrefill = ""
        }) { value ->
            projectDialog = null
            invitationPrefill = ""
            if (connection != null) perform({
                val id = if (join) connection.joinProject(value) else connection.createProject(value)
                connection.projects().let { it to it.first { item -> item.id == id } }
            }) { (available, added) ->
                projects = available
                selectProject(added)
            }
        }
    }
    if (showingInvite && connection != null && team != null) {
        InviteMemberDialog(work, invite, error, { showingInvite = false; invite = "" },
            onCopy = { copy(it); showingInvite = false; invite = "" },
            onLink = { role -> perform({ connection.inviteLink(team, role) }) { invite = it } },
            onNickname = { nickname, role ->
                perform({ connection.inviteNickname(team, nickname, role) }) {
                    showingInvite = false
                    message = "Invitația a fost trimisă către " + nickname + "."
                }
            })
    }
    val twoFactor = otpActive
    if (twoFactor != null && connection != null) {
        TwoFactorDialog(twoFactor, otpSecret, recovery, work, error, close = {
            otpActive = null; otpSecret = ""; recovery = emptyList()
        }, setup = { perform({ connection.prepareOtp() }) { otpSecret = it } }, submit = { code ->
            if (twoFactor) perform({ connection.disableOtp(code) }) {
                otpActive = null; message = "Autentificarea în doi pași a fost dezactivată."
            } else perform({ connection.confirmOtp(code) }) { recovery = it }
        })
    }
    LaunchedEffect(activity != null, team, connection) {
        if (activity == null || connection == null || team == null) return@LaunchedEffect
        while (true) {
            delay(5000)
            try {
                val next = withContext(Dispatchers.IO) {
                    connection.audit(team) to if (team.manages) connection.clients(team) else emptyList()
                }
                activity = next.first
                clientStatuses = next.second
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { }
        }
    }
    activity?.let { ActivityDialog(it, clientStatuses) { activity = null } }
    if (assistant && connection != null && team != null) {
        AssistantDialog(work, answer, error, { assistant = false; answer = null }) { question ->
            answer = null
            perform({ connection.askProject(team, question) }) { answer = it }
        }
    }
    confirmation?.let { confirm ->
        AlertDialog(onDismissRequest = { confirmation = null }, title = { Text(confirm.title) },
            text = { Text(confirm.description) },
            confirmButton = { Button(onClick = { confirmation = null; confirm.action() }) { Text(confirm.buttonLabel) } },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Anulează") } })
    }
    val repairing = repairSource
    if (repairing != null && connection != null && team != null && current != null) {
        RepairDialog(repairing, repairSuggestion, work, repairStatus, onAnalyze = { instruction ->
            repairStatus = ""
            perform({ connection.suggestCorrection(team, repairing, instruction) }, failed = { repairStatus = it }) {
                repairSuggestion = it
            }
        }, onApply = { corrected ->
            repairStatus = ""
            perform({
                val workspace = Workspace(database)
                val held = connection.locks(team).any { it.path == repairing.path && it.owner != connection.member }
                check(!held) { "Un coleg a rezervat fișierul. Aplică propunerea după eliberare." }
                workspace.applyCorrection(current.root, repairing, corrected)
            }, failed = { repairStatus = it }) { next ->
                state = next
                repairSource = null
                repairSuggestion = null
                message = if (next.automatic) "Corectarea a fost salvată. Se va sincroniza automat."
                    else "Corectarea a fost salvată. Verifică și aprobă modificarea."
                rescan++
            }
        }, onClose = { repairSource = null; repairSuggestion = null })
    }

    val item = conflict
    if (item != null && connection != null && team != null && current != null) {
        ResolveDialog(item, conflictText, team.editable, work, conflictStatus, { conflict = null },
            onSuggest = {
                perform({
                    TeamSync(Workspace(database), connection, team).conflictText(current, item, suggest = true)
                }, failed = { conflictStatus = it }) {
                    conflictText = it
                    conflictStatus = ""
                }
            }) { choice, merged ->
            perform({
                val workspace = Workspace(database)
                val engine = TeamSync(workspace, connection, team)
                val proposal = conflictText
                if (choice == ConflictChoice.MERGED && proposal?.proposalId != null && merged == proposal.draft) {
                    check(proposal.canDecide) { "Decizia aparține administratorului sau autorilor." }
                    connection.decideProposal(team, proposal.proposalId, true)
                    engine.synchronize(workspace.inspect(current.root))
                } else engine.resolve(workspace.inspect(current.root), item, choice, merged)
                workspace.inspect(current.root)
            }, failed = { conflictStatus = it }) {
                state = it
                conflict = null
                rescan++
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        WorkspaceHeader(connection?.member, accessFile == null, team, mounts, !work && !choosing,
            switchTo = ::selectProject,
            twoFactor = { if (connection != null) perform({ connection.otpEnabled() }) { otpActive = it } },
            logout = {
                if (connection != null) perform({
                    runCatching { connection.logout() }
                    Files.deleteIfExists(session)
                }) { clearConnection() }
            }, onExit = onExit)
        if (work) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp)) else HorizontalDivider(color = Border)
        Row(Modifier.weight(1f).fillMaxWidth()) {
            if (connection != null) {
                Sidebar(page, Modifier.width(166.dp), allowWorkspacePages = team != null,
                    review = current?.automatic == false, deliver = accessFile == null, invitations = inbox.size) { page = it }
                VerticalDivider(color = Border)
            }
            Column(Modifier.weight(1f).fillMaxHeight().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (error.isNotEmpty()) ErrorBanner(error) { error = "" }
                if (message.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(message, Modifier.weight(1f), color = Green)
                    TextButton(onClick = { message = "" }) { Text("Închide") }
                }
                if (connection == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    AccountForm(work, otpRequested) { user, password, register, otp ->
                        perform({
                            val opened = TeamServer.authenticate(endpoint, user, password, register, otp)
                            opened.saveSession(session)
                            loadWorkspace(opened)
                        }) { opened ->
                            otpRequested = false
                            message = ""
                            state = opened.state
                            history = opened.history
                            server = opened.server
                            mounts = opened.mounts
                            onLinked(mounts.isNotEmpty())
                            opened.project?.let(::showProject)
                        }
                    }
                } else if ((page == Page.MEMBERS || page == Page.MERGES) && team != null) {
                    CollaborationPage(connection, team, page == Page.MEMBERS, !work,
                        onChanged = { rescan++ }, onError = { error = it })
                } else if (page == Page.SETTINGS) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("Setări", style = MaterialTheme.typography.headlineSmall)
                        Text("SmartSync AI " + APP_VERSION + " · Local")
                        HorizontalDivider()
                        Text("Sincronizare rapidă", style = MaterialTheme.typography.titleMedium)
                        Text("Fișierele proiectului se verifică automat aproximativ la fiecare două secunde.", color = Muted)
                        if (team != null) Button(enabled = !work, onClick = {
                            perform({ connection.audit(team) to if (team.manages) connection.clients(team) else emptyList() }) {
                                activity = it.first
                                clientStatuses = it.second
                            }
                        }) { Text("Deschide jurnalul proiectului") }
                    }
                } else if (page == Page.DELIVERY && accessFile == null) {
                    DeliveryPage(deliveryFile, deliveryReceipt, sentFiles, work || choosing,
                        onChoose = ::chooseDeliveryFile,
                        onFileDropped = { file ->
                            if (file != null && Files.isRegularFile(file)) {
                                error = ""
                                deliveryFile = file
                            } else error = "Trage un singur fișier."
                        },
                        onSend = { pdf ->
                            val file = deliveryFile
                            if (file != null) perform({
                                val receipt = connection.deliver(file, pdf)
                                receipt to runCatching { DeliveryHistory(database, connection.accountIdentity).add(receipt) }
                            }) { (receipt, result) ->
                                deliveryReceipt = receipt
                                sentFiles = result.getOrElse {
                                    error = "Linkul este activ, dar nu a putut fi salvat în istoricul local."
                                    listOf(receipt) + sentFiles.filterNot { it.code == receipt.code }
                                }
                            }
                        },
                        onOpen = { deliveryReceipt = it },
                        onCopy = { copy(it) },
                        onRevoke = { code ->
                            perform({
                                val revoked = runCatching { connection.revokeDelivery(code) }
                                val failure = revoked.exceptionOrNull()
                                if (failure != null && (failure !is TeamRequestException || failure.status != 404)) throw failure
                                runCatching { DeliveryHistory(database, connection.accountIdentity).remove(code) }
                            }) { result ->
                                if (deliveryReceipt?.code == code) deliveryReceipt = null
                                sentFiles = result.getOrElse { sentFiles.filterNot { it.code == code } }
                                message = "Link dezactivat."
                            }
                        },
                        onReceive = { perform({ OsDesktop.getDesktop().browse(connection.deliveryPortal()) }) {} })
                } else if (page == Page.SHARED || current == null || team == null) {
                    TeamProjects(projects, team, accessFile != null, !work && !choosing, inbox, mounts, statuses,
                        onAnswer = { item, accept ->
                            perform({
                                val id = connection.answerInvite(item, accept)
                                val available = connection.projects()
                                available to if (accept) available.firstOrNull { it.id == id } else null
                            }) { (available, added) ->
                                projects = available
                                inbox = inbox.filterNot { it.id == item.id }
                                if (added != null) selectProject(added)
                            }
                        },
                        onCreate = { projectDialog = false }, onJoin = { projectDialog = true },
                        onLeave = { leaving ->
                            confirmation = Confirmation(
                                if (leaving.owner) "Deconectezi proiectul?" else "Părăsești proiectul?",
                                "Sincronizarea acestui proiect se oprește. Fișierele locale se păstrează.",
                                if (leaving.owner) "Deconectează" else "Părăsește") {
                                perform({
                                    if (!leaving.owner) connection.leaveProject(leaving)
                                    Workspace(database).unlinkProject(connection.accountIdentity, leaving)
                                    connection.projects()
                                }) { available ->
                                    projects = available
                                    mounts = mounts.filterNot { it.project.id == leaving.id }
                                    statuses.remove(leaving.id)
                                    lockStatuses.remove(leaving.id)
                                    if (project?.id == leaving.id) {
                                        project = null
                                        state = null
                                        history = emptyList()
                                    }
                                    page = Page.SHARED
                                    onLinked(mounts.isNotEmpty())
                                    message = if (leaving.owner) "Directorul a fost deconectat." else "Ai părăsit proiectul."
                                }
                            }
                        }, onDelete = ::deleteProject, onSelect = ::selectProject)
                } else when (page) {
                    Page.SYNC -> AutomaticSyncPage(current, team, view, selectedStatus.running, selectedStatus.lastSuccess, selectedStatus.error,
                        idle = idle, onOpen = { openFolder(current.root) },
                        inboxCount = inbox.size, onInbox = { page = Page.SHARED },
                        onReview = { page = Page.REVIEW },
                        onAutomatic = { enabled ->
                            perform({ Workspace(database).inspect(current.root, mode = enabled) }) {
                                state = it
                                rescan++
                            }
                        },
                        onAsk = { error = ""; assistant = true },
                        onActivity = {
                            perform({ connection.audit(team) to if (team.manages) connection.clients(team) else emptyList() }) {
                                activity = it.first
                                clientStatuses = it.second
                            }
                        },
                        onInvite = { error = ""; showingInvite = true },
                        onDelete = { deleteProject(team) }, canDelete = !work && !choosing,
                        onConflict = ::openConflict)
                    Page.FILES -> {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(search, { search = it }, Modifier.weight(1f), singleLine = true,
                                label = { Text("Caută fișiere") })
                            if (directory.isNotEmpty()) SecondaryAction("Navighează în sus", true) {
                                directory = directory.substringBeforeLast('/', "")
                            }
                            SecondaryAction("Deschide folderul", true) { openFolder(current.root.resolve(directory)) }
                        }
                        val rows = remember(current, directory, search) { visibleRows(current, directory, search, FileFilter.ALL, false) }
                        val active = rows.firstOrNull { it.path == selected && !it.folder }
                        val now = Instant.now().epochSecond
                        val localLocks = lockStatuses[team.id]
                        val liveLocks = (localLocks?.locks ?: view?.locks.orEmpty()).filter { it.expires > now }.associateBy(TeamLock::path)
                        FileTable(rows, active, Modifier.weight(1f), dashboard = false, canReview = false, onReview = {},
                            locks = liveLocks, member = connection.member) {
                            if (it.folder) {
                                directory = it.path
                                search = ""
                                selected = null
                            } else selected = it.path
                        }
                        if (active != null) {
                            val entry = active.file
                            val lock = liveLocks[active.path]
                            val mine = lock?.owner == connection.member
                            val available = lock == null || mine
                            if (lock != null) {
                                val holder = when {
                                    mine -> "Rezervat pentru tine"
                                    localLocks == null -> "Editează " + lock.owner
                                    active.path in localLocks.failedPaths -> "Editează ${lock.owner} · Protecția locală nu a putut fi activată"
                                    else -> "Doar citire · Editează " + lock.owner
                                }
                                Text(holder + " · până la " + displayDate.format(Instant.ofEpochSecond(lock.expires)),
                                    color = if (mine) Green else Amber)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (entry != null && team.editable && canOpenForEditing(active.path)) {
                                    Button(onClick = { editFile(current, team, entry, lock) }, enabled = idle && available) {
                                        Text("Editează")
                                    }
                                }
                                if (entry != null && team.editable && canSuggestRepair(active.path) && entry.bytes <= 12000) {
                                    TextButton(enabled = idle && available, onClick = {
                                        perform({ readRepairSource(Workspace(database), current.root, active.path) }) {
                                            repairSource = it
                                            repairSuggestion = null
                                            repairStatus = ""
                                        }
                                    }) { Text("Corectează cu AI") }
                                }
                                if (team.editable && lock != null && (mine || team.owner)) {
                                    TextButton(enabled = idle, onClick = {
                                        if (mine) perform({
                                            TeamSync(Workspace(database), connection, team).finishFileEdit(current.root, active.path)
                                        }) { next ->
                                            state = next
                                            message = "Rezervarea a fost eliberată."
                                            rescan++
                                        } else confirmation = Confirmation("Deblochezi fișierul?",
                                            "Fișierul este rezervat de " + lock.owner + ".", "Deblochează") {
                                            perform({ connection.setLock(team, active.path, release = true) }) {
                                                message = "Rezervarea a fost eliberată."
                                                rescan++
                                            }
                                        }
                                    }) { Text(if (mine) "Am terminat" else "Deblochează") }
                                }
                                if (accessFile == null && active.file != null) SecondaryAction("Trimite", !work) {
                                    deliveryFile = current.root.resolve(active.path)
                                    message = ""
                                    page = Page.DELIVERY
                                }
                                if (active.path.endsWith(".docx", ignoreCase = true)) SecondaryAction("Salvează PDF", idle) {
                                    perform({ connection.pdf(team, active.path) }) { bytes ->
                                        SwingUtilities.invokeLater {
                                            val chooser = JFileChooser(current.root.toFile())
                                            chooser.selectedFile = current.root.resolve(active.path.substringAfterLast('/').substringBeforeLast('.') + ".pdf").toFile()
                                            if (chooser.showSaveDialog(owner) == JFileChooser.APPROVE_OPTION) {
                                                val target = chooser.selectedFile.toPath()
                                                scope.launch {
                                                    perform({ Files.write(target, bytes, java.nio.file.StandardOpenOption.CREATE_NEW) }) {
                                                        message = "PDF salvat."
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            FileDetails(current.root, active, Modifier.fillMaxWidth().height(150.dp),
                                copy = { copy(it) })
                        }
                    }
                    Page.HISTORY, Page.REVIEW -> VersionPanel(database, current, page == Page.REVIEW, selected, history, idle,
                        onApprove = { perform({ Workspace(database).inspect(current.root, approve = current) }) {
                            state = it
                            page = Page.SYNC
                            rescan++
                        } }) { version, sha, label ->
                        val expected = current.files.firstOrNull { it.path == version.path }?.sha
                        confirmation = Confirmation("Restaurezi $label?",
                            "Versiunea restaurată va deveni versiunea curentă și se va sincroniza cu echipa.", "Restaurează") {
                            perform({
                                check(connection.locks(team).none { it.path == version.path && it.owner != connection.member }) {
                                    "Un coleg editează fișierul. Restaurează versiunea după eliberare."
                                }
                                val workspace = Workspace(database)
                                workspace.restore(current.root, version, sha, expected)
                                workspace.inspect(current.root)
                            }) {
                                state = it
                                rescan++
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
    }
}

private data class Startup(val state: WorkspaceState?, val history: List<Revision>,
    val server: TeamServer?, val project: TeamProject?, val mounts: List<ProjectMount>)

private data class Confirmation(val title: String, val description: String, val buttonLabel: String = "Confirmă",
    val action: () -> Unit)


internal fun readPreview(root: Path, relative: String): Preview {
    return try {
        val file = root.resolve(relative).toRealPath()
        if (!file.startsWith(root) || !Files.isRegularFile(file)) return Preview("Fișier indisponibil.")
        val bytes = Files.newInputStream(file).use { it.readNBytes(12292) }
        if (bytes.any { it == 0.toByte() }) return Preview("Previzualizare disponibilă pentru fișiere text UTF-8.")
        val output = java.nio.CharBuffer.allocate(bytes.size)
        val truncated = bytes.size > 12288
        val input = ByteBuffer.wrap(bytes, 0, minOf(bytes.size, 12288))
        val result = Charsets.UTF_8.newDecoder().decode(input, output, !truncated)
        if (result.isError) result.throwException()
        output.flip()
        Preview(output.toString().removePrefix("\uFEFF").ifEmpty { "Fișier gol." }, truncated, true)
    } catch (_: CharacterCodingException) {
        Preview("Previzualizare disponibilă pentru fișiere text UTF-8.")
    } catch (_: java.io.IOException) { Preview("Fișierul nu poate fi citit.") }
}
internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1048576 -> String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0)
    bytes >= 1024 -> String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0)
    else -> "$bytes B"
}

private fun smoke() {
    val sandbox = Files.createTempDirectory("smartsync-demo")
    val root = Files.createDirectory(sandbox.resolve("proiect"))
    val db = sandbox.resolve("client.sqlite")
    val file = root.resolve("config.json")
    try {
        Files.writeString(file, """{"port":8080}""")
        val engine = Workspace(db)
        val created = engine.inspect(root)
        check(created.pending == listOf(Change("config.json", "Nou")))
        check(Workspace(db).recentProjects() == listOf(root.toRealPath()))
        check(readPreview(root.toRealPath(), "config.json") == Preview("""{"port":8080}""", available = true))
        check(!readPreview(root.toRealPath(), "../client.sqlite").available)
        Files.writeString(file, """{"port":8081}""")
        check(runCatching { engine.inspect(root, approve = created) }.isFailure)
        val canonical = root.toRealPath()
        val protection = LocalEditProtection(engine, canonical)
        val hold = TeamLock("config.json", "coleg", 200, "edit")
        check(protection.reconcile(listOf(hold), "local", now = 100).isEmpty())
        check(Files.readString(file) == """{"port":8081}""")
        check(runCatching { Files.writeString(file, "Modificare blocată") }.isFailure)
        if (!System.getProperty("os.name").startsWith("Linux")) {
            val replacement = Files.writeString(canonical.resolve("replaced.tmp"), "Înlocuire blocată")
            check(runCatching { Files.move(replacement, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }.isFailure)
            Files.delete(replacement)
        }
        protection.updateFromServer("config.json") { Files.writeString(file, """{"port":8181}""") }
        check(Files.readString(file) == """{"port":8181}""")
        check(runCatching { Files.writeString(file, "Modificare blocată") }.isFailure)
        check(protection.reconcile(listOf(hold), "local", now = 200).isEmpty())
        Files.writeString(file, """{"port":8081}""")
        check(engine.inspect(root, approve = engine.inspect(root)).pending.isEmpty())
        Files.writeString(file, """{"port":8082}""")
        check(Workspace(db).inspect(root).pending.single().kind == "Modificat")
        check(engine.inspect(root, mode = true).pending.isEmpty())
        val change = Workspace(db).history(canonical).first().files.single()
        val old = requireNotNull(change.before)
        val new = requireNotNull(change.after)
        val oldText = Files.readString(requireNotNull(engine.savedFile(old)))
        val newText = Files.readString(requireNotNull(engine.savedFile(new)))
        check(oldText == """{"port":8081}""" && newText == """{"port":8082}""")
        check(lineDiff(listOf(oldText), listOf(newText)).map { it.prefix } == listOf('-', '+'))
        check(runCatching { engine.restore(canonical, change, old, old) }.isFailure)
        engine.restore(canonical, change, old, new)
        check(Files.readString(file) == oldText)
        check(engine.inspect(root, mode = false).pending.single().kind == "Modificat")
        check(engine.inspect(root, approve = engine.inspect(root)).pending.isEmpty())
        Files.delete(file)
        check(Workspace(db).inspect(root, mode = false).pending.single().kind == "Șters")
        engine.inspect(root, approve = engine.inspect(root))
        val deleted = engine.history(canonical).first().files.single()
        check(deleted.kind == "Șters" && deleted.before == old && deleted.after == null)
        engine.restore(canonical, deleted, old, null)
        check(Files.readString(file) == oldText)
        engine.createFolder(canonical, "", "documente")
        check(runCatching { engine.createFolder(canonical, "", "../extern") }.isFailure)
        val source = Files.writeString(sandbox.resolve("notițe.txt"), "Test import")
        engine.importFile(canonical, "documente", source)
        Files.writeString(source, "Conținut nou")
        check(runCatching { engine.importFile(canonical, "documente", source) }.isFailure)
        check(Files.readString(canonical.resolve("documente/notițe.txt")) == "Test import")
        val imported = engine.inspect(canonical)
        check(imported.directories == listOf("documente"))
        check(imported.pending.any { it == Change("documente/notițe.txt", "Nou") })
        check(visibleRows(imported, "", "", FileFilter.ALL, false).first().folder)
        check(visibleRows(imported, "documente", "", FileFilter.ALL, false).single().path == "documente/notițe.txt")
        check(visibleRows(imported, "", "NOTIȚE", FileFilter.ALL, false).single().path == "documente/notițe.txt")
        val receipt = FileDelivery("ABCDEFGH23456789", "notițe.txt", 12,
            Instant.now().epochSecond + 60, "https://example.test/share/ABCDEFGH23456789")
        val deliveries = DeliveryHistory(db, "owner")
        check(deliveries.add(receipt) == listOf(receipt))
        check(DeliveryHistory(db, "owner").active() == listOf(receipt))
        check(DeliveryHistory(db, "other").active().isEmpty())
        check(deliveries.active(receipt.expires).isEmpty())
        check(deliveries.remove(receipt.code).isEmpty())

        val mounted = Files.createDirectory(sandbox.resolve("mounted"))
        Files.writeString(mounted.resolve("tracked.txt"), "original local data")
        val identity = ProjectRootIdentity(db, "owner", mounted)
        val peer = "example|workspace"
        val tracked = mapOf("tracked.txt" to "4".repeat(64))
        engine.saveSyncBase(mounted, peer, tracked)
        identity.verify(engine, peer)
        val attrs = Files.readAttributes(mounted, java.nio.file.attribute.BasicFileAttributes::class.java)
        if (attrs.fileKey() != null) {
            Files.move(mounted, sandbox.resolve("previous-mount"))
            Files.createDirectory(mounted)
            check(runCatching { identity.verify(engine, peer) }.exceptionOrNull() is ProjectRootChanged)
            check(engine.syncBase(mounted, peer) == tracked)
            identity.reconnect(engine, peer)
            check(engine.syncBase(mounted, peer).isEmpty())
            identity.verify(engine, peer)
        }
        val repairPath = root.resolve("repair.json")
        Files.writeString(repairPath, """{"a": 1,}""")
        val original = readRepairSource(engine, canonical, "repair.json")
        val repaired = engine.applyCorrection(canonical, original, """{"a": 1}""")
        check(Files.readString(repairPath) == """{"a": 1}""")
        check(engine.savedFile(original.sha) != null)
        check(repaired.pending.any { it.path == "repair.json" })
        check(runCatching { engine.applyCorrection(canonical, original, """{"a": 2}""") }.isFailure)
        check(Files.readString(repairPath) == """{"a": 1}""")
        println("PASS: istoric, restaurare, căutare, livrări persistente, protecție la înlocuirea directorului și aplicare AI fără suprascriere")
    } finally { sandbox.toFile().deleteRecursively() }
}
