package smartsync

import java.nio.file.Path
import java.nio.file.WatchService
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class LocalLockStatus(val locks: List<TeamLock>, val failedPaths: Set<String>)

internal data class SyncStatus(
    val view: SyncView? = null, val lastSuccess: Instant? = null, val error: String = "", val running: Boolean = false,
    val needsRelink: Boolean = false
)

internal data class SyncSnapshot(val local: WorkspaceState, val history: List<Revision>)

internal suspend fun monitorProject(
    database: Path,
    mount: ProjectMount,
    connection: TeamServer,
    isPaused: () -> Boolean,
    refreshRequest: () -> Int,
    onStatus: (SyncStatus, SyncSnapshot?) -> Unit,
    onLocks: (LocalLockStatus) -> Unit,
    onExpired: suspend (String) -> Boolean,
    onUnavailable: suspend () -> Unit = {},
    onMembership: (TeamProject) -> Unit = {}
) = coroutineScope {
    val workspace = withContext(Dispatchers.IO) { Workspace(database) }
    val protection = LocalEditProtection(workspace, mount.root)
    var activeProject = mount.project
    var engine = TeamSync(workspace, connection, activeProject, protection)

    suspend fun checkMembership(forceRefresh: Boolean = false): Boolean {
        val latest = withContext(Dispatchers.IO) { connection.projectAccess(mount.project.id, forceRefresh) }
        if (latest == null) {
            withContext(Dispatchers.IO) { workspace.unlinkProject(connection.accountIdentity, mount.project, mount.root) }
            onUnavailable()
            return false
        }
        if (latest != activeProject) {
            withContext(Dispatchers.IO) { workspace.updateProjectMembership(mount.root, connection.accountIdentity, latest) }
            activeProject = latest
            engine = TeamSync(workspace, connection, latest, protection)
            onMembership(latest)
        }
        return true
    }
    val identity = ProjectRootIdentity(database, connection.accountIdentity, mount.root)
    val peer = connection.endpoint + "|" + mount.project.id
    val useWatcher = !System.getProperty("os.name").startsWith("Mac")
    var watcher: WatchService? = null
    var watchedDirectories: List<String>? = null
    var nextPoll = 0L
    var seenRefresh = refreshRequest()
    var status = SyncStatus()
    var diagnostic = "connecting"
    val reporter = launch {
        while (true) {
            withContext(Dispatchers.IO) {
                runCatching { connection.reportStatus(mount.project, diagnostic) }
            }
            delay(20_000)
        }
    }
    val shutdown = Thread { runCatching { protection.reconcile(emptyList(), connection.member) } }
    Runtime.getRuntime().addShutdownHook(shutdown)
    val lockReader = launch {
        var observed = emptyList<TeamLock>()
        while (true) {
            val local = withContext(Dispatchers.IO) {
                try {
                    observed = connection.locks(mount.project, timeout = 5)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is TeamRequestException && e.status in setOf(401, 403, 404)) observed = emptyList()
                }
                val now = Instant.now().epochSecond
                observed = observed.filter { it.expires > now }
                val failed = try {
                    identity.verify(workspace, peer)
                    protection.reconcile(observed, connection.member, now)
                } catch (_: Exception) {
                    observed.filter { it.owner != connection.member }.mapTo(mutableSetOf(), TeamLock::path)
                }
                LocalLockStatus(observed, failed)
            }
            onLocks(local)
            delay(2000)
        }
    }
    try {
        while (true) {
            val activeWatcher = watcher
            val changed = if (activeWatcher == null) {
                delay(250)
                false
            } else withContext(Dispatchers.IO) {
                val key = activeWatcher.poll(200, TimeUnit.MILLISECONDS)
                if (key == null) false else {
                    val root = key.watchable() as Path
                    val changedPath = key.pollEvents().any { event ->
                        val name = event.context() as? Path
                        name == null || !workspace.ignoredEvent(root.resolve(name))
                    }
                    !key.reset() || changedPath
                }
            }
            if (changed) {
                delay(200)
                nextPoll = 0L
            }
            val requested = refreshRequest()
            if (requested != seenRefresh) {
                seenRefresh = requested
                nextPoll = 0L
            }
            if (System.nanoTime() < nextPoll) continue
            nextPoll = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            var scan: WorkspaceState? = null
            try {
                val membershipFailure = try {
                    if (!checkMembership()) return@coroutineScope
                    null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (failure is TeamRequestException && failure.status == 401) throw failure
                    failure
                }
                if (isPaused()) {
                    if (membershipFailure != null) throw membershipFailure
                    continue
                }
                onStatus(status.copy(running = true), null)
                diagnostic = "scanning"
                val local = withContext(Dispatchers.IO) {
                    identity.verify(workspace, peer)
                    workspace.inspect(mount.root, rememberProject = false).also { identity.verify(workspace, peer) }
                }
                scan = local
                if (useWatcher && (watcher == null || watchedDirectories != local.directories)) {
                    watcher?.close()
                    watcher = withContext(Dispatchers.IO) { runCatching { workspace.watch(local) }.getOrNull() }
                    watchedDirectories = local.directories
                }
                if (membershipFailure != null) throw membershipFailure
                diagnostic = "synchronizing"
                val (updated, view, history) = withContext(Dispatchers.IO) {
                    val (synchronized, nextView) = engine.synchronize(local)
                    Triple(synchronized, nextView, workspace.history(synchronized.root))
                }
                val notify = view.conflicts.any { it !in status.view?.conflicts.orEmpty() }
                diagnostic = when {
                    view.conflicts.isNotEmpty() -> "conflict"
                    view.blockedPaths.isNotEmpty() -> "blocked"
                    else -> "ready"
                }
                status = SyncStatus(view, Instant.now())
                onStatus(status, SyncSnapshot(updated, history))
                if (notify) withContext(Dispatchers.IO) { notifyConflict(activeProject.name) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is TeamRequestException && e.status in setOf(403, 404)) {
                    try {
                        if (!checkMembership(forceRefresh = true)) return@coroutineScope
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (membershipFailure: TeamRequestException) {
                        if (membershipFailure.status == 401 && onExpired(membershipFailure.message.orEmpty())) return@coroutineScope
                    } catch (_: Exception) {
                        // Only an authoritative membership listing can detach a project.
                    }
                }
                if (e is TeamRequestException && e.status == 401 && onExpired(e.message.orEmpty())) return@coroutineScope
                diagnostic = when {
                    e is java.nio.file.NoSuchFileException || e is ProjectRootChanged -> "folder_error"
                    e is TeamRequestException && e.status in setOf(401,403,404) -> "access_error"
                    e is java.io.IOException -> "network_error"
                    else -> "sync_error"
                }
                val message = when {
                    e is java.nio.file.NoSuchFileException && scan == null -> "Directorul proiectului este indisponibil."
                    e is java.io.IOException -> "Modificările rămân aici și se trimit când revine conexiunea."
                    else -> e.message ?: "Sincronizarea va fi reîncercată."
                }
                if (scan == null && watcher != null) {
                    watcher.close()
                    watcher = null
                }
                val snapshot = scan?.let { checked ->
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val latest = workspace.inspect(checked.root, rememberProject = false)
                            SyncSnapshot(latest, workspace.history(latest.root))
                        }.getOrNull()
                    }
                }
                status = status.copy(error = message, needsRelink = e is ProjectRootChanged)
                onStatus(status, snapshot)
            }
        }
    } finally {
        watcher?.close()
        withContext(NonCancellable + Dispatchers.IO) {
            reporter.cancelAndJoin()
            lockReader.cancelAndJoin()
            runCatching { protection.reconcile(emptyList(), connection.member) }
            runCatching { Runtime.getRuntime().removeShutdownHook(shutdown) }
        }
        onStatus(status.copy(running = false), null)
    }
}
